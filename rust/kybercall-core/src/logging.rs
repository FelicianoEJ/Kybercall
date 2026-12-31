//! In-app structured `tracing::Subscriber` forwarding Rust core, Iroh QUIC, and MoQ logs
//! directly to the host UI's configurable log store with live runtime level filtering.

use std::cell::Cell;
use std::fmt::{self, Write as _};
use std::sync::atomic::{AtomicU8, AtomicU64, Ordering};
use std::sync::{Arc, Once, RwLock};
use std::time::{SystemTime, UNIX_EPOCH};

use tracing::field::{Field, Visit};
use tracing::span::{Attributes, Id, Record};
use tracing::{Event, Level, Metadata, Subscriber};

use crate::events::{CoreEventSink, LogLevel, LogRecord};

static GLOBAL_MAX_LEVEL: AtomicU8 = AtomicU8::new(LogLevel::Info as u8);
static GLOBAL_SINK: RwLock<Option<Arc<dyn CoreEventSink>>> = RwLock::new(None);
static NEXT_SPAN_ID: AtomicU64 = AtomicU64::new(1);
static SUBSCRIBER_INIT: Once = Once::new();

thread_local! {
    static IN_LOG_DISPATCH: Cell<bool> = const { Cell::new(false) };
}

/// Installs the global Kybercall `tracing` subscriber once per process.
/// Safe to invoke multiple times (subsequent calls are no-ops).
pub fn init_tracing_bridge() {
    SUBSCRIBER_INIT.call_once(|| {
        let _ = tracing::subscriber::set_global_default(KybercallTracingSubscriber);
    });
}

/// Updates the active Rust log filter level dynamically at runtime (zero restart).
pub fn set_global_log_level(level: LogLevel) {
    GLOBAL_MAX_LEVEL.store(level as u8, Ordering::Release);
    tracing::callsite::rebuild_interest_cache();
}

pub fn current_global_log_level() -> LogLevel {
    LogLevel::from_u8(GLOBAL_MAX_LEVEL.load(Ordering::Acquire))
}

/// Registers (or replaces) the host sink receiving structured Rust log records.
pub fn set_global_log_sink(sink: Arc<dyn CoreEventSink>) {
    if let Ok(mut guard) = GLOBAL_SINK.write() {
        *guard = Some(sink);
    }
}

struct KybercallTracingSubscriber;

impl Subscriber for KybercallTracingSubscriber {
    fn enabled(&self, metadata: &Metadata<'_>) -> bool {
        let max = current_global_log_level();
        if max == LogLevel::Off {
            return false;
        }
        let evt_level = LogLevel::from_tracing(*metadata.level());
        // Keep kybercall_* logs up to configured level; cap noisy third-party crates at Info/Warn
        // unless the user explicitly selects Debug or Trace in Developer Settings.
        let target = metadata.target();
        let is_kybercall = target.starts_with("kybercall") || target.starts_with("iroh") || target.starts_with("moq");
        if !is_kybercall && (evt_level as u8) > (LogLevel::Warn as u8) {
            return false;
        }
        (evt_level as u8) <= (max as u8)
    }

    fn new_span(&self, _span: &Attributes<'_>) -> Id {
        Id::from_u64(NEXT_SPAN_ID.fetch_add(1, Ordering::Relaxed))
    }

    fn record(&self, _span: &Id, _values: &Record<'_>) {}

    fn record_follows_from(&self, _span: &Id, _follows: &Id) {}

    fn event(&self, event: &Event<'_>) {
        if !self.enabled(event.metadata()) {
            return;
        }
        IN_LOG_DISPATCH.with(|flag| {
            if flag.get() {
                return;
            }
            flag.set(true);

            let mut visitor = MessageVisitor::default();
            event.record(&mut visitor);

            let record = LogRecord {
                timestamp_ms: SystemTime::now()
                    .duration_since(UNIX_EPOCH)
                    .unwrap_or_default()
                    .as_millis() as i64,
                level: LogLevel::from_tracing(*event.metadata().level()),
                target: event.metadata().target().to_string(),
                message: visitor.finish(),
            };

            let sink = GLOBAL_SINK.read().ok().and_then(|g| g.clone());
            if let Some(sink) = sink {
                sink.on_log_record(record);
            }

            flag.set(false);
        });
    }

    fn enter(&self, _span: &Id) {}

    fn exit(&self, _span: &Id) {}
}

#[derive(Default)]
struct MessageVisitor {
    message: Option<String>,
    fields: String,
}

impl MessageVisitor {
    fn finish(self) -> String {
        match (self.message, self.fields.is_empty()) {
            (Some(msg), true) => msg,
            (Some(msg), false) => format!("{msg} | {}", self.fields),
            (None, false) => self.fields,
            (None, true) => String::new(),
        }
    }

    fn push_kv(&mut self, name: &str, value: impl fmt::Display) {
        if name == "message" {
            self.message = Some(value.to_string());
            return;
        }
        if !self.fields.is_empty() {
            self.fields.push_str(", ");
        }
        let _ = write!(&mut self.fields, "{name}={value}");
    }
}

impl Visit for MessageVisitor {
    fn record_debug(&mut self, field: &Field, value: &dyn fmt::Debug) {
        if field.name() == "message" {
            self.message = Some(format!("{value:?}"));
        } else {
            self.push_kv(field.name(), format_args!("{value:?}"));
        }
    }

    fn record_str(&mut self, field: &Field, value: &str) {
        self.push_kv(field.name(), value);
    }

    fn record_i64(&mut self, field: &Field, value: i64) {
        self.push_kv(field.name(), value);
    }

    fn record_u64(&mut self, field: &Field, value: u64) {
        self.push_kv(field.name(), value);
    }

    fn record_bool(&mut self, field: &Field, value: bool) {
        self.push_kv(field.name(), value);
    }
}

impl LogLevel {
    pub fn from_tracing(level: Level) -> Self {
        match level {
            Level::ERROR => Self::Error,
            Level::WARN => Self::Warn,
            Level::INFO => Self::Info,
            Level::DEBUG => Self::Debug,
            Level::TRACE => Self::Trace,
        }
    }

    pub fn from_u8(val: u8) -> Self {
        match val {
            0 => Self::Off,
            1 => Self::Error,
            2 => Self::Warn,
            3 => Self::Info,
            4 => Self::Debug,
            _ => Self::Trace,
        }
    }
}
