# Kybercall Terms of Use

**Effective Date:** December 30, 2026  
**Application:** Kybercall (`net.felicianoej.kybercall`)  
**Website:** https://www.felicianoej.net/  
**License:** GNU Affero General Public License v3.0 (`AGPL-3.0-only`) — see [LICENSE](LICENSE)

---

## 1. Open-Source Software & License

Kybercall is free, open-source software licensed under the **GNU Affero General Public License v3.0 (`AGPL-3.0-only`)**. Your rights to use, inspect, modify, self-host, and redistribute Kybercall are governed by the terms of [LICENSE](LICENSE). Nothing in these Terms restricts any right granted to you under the GNU AGPLv3.

---

## 2. Not for Emergency Calls (No 911 / 112 / E911)

**Kybercall is NOT a replacement for your mobile carrier or landline telephone service and CANNOT make emergency calls** (such as 911, 112, 999, or any other emergency dispatch service). Always maintain an independent, reliable way to contact emergency services.

---

## 3. Serverless Architecture & Your Responsibility

Kybercall runs entirely on your device with no central operator, no account recovery desk, and no backdoor access:

- **Key & Data Custody**: You are solely responsible for securing your device, configuring biometric/PIN locks, and maintaining copies of any files you wish to keep.
- **Irreversible Self-Destruct**: If you trigger **Self-Destruct Wipe** (manually by typing `WIPE`, or automatically via failed-unlock or inactivity rules), your cryptographic identity, Keystore key, vault, chats, groups, and encrypted blobs are **permanently destroyed and cannot be recovered by anyone**.
- **Third-Party Infrastructure**: Kybercall starts with zero hardcoded servers. If you choose to configure public, community, or third-party Iroh relays, Pkarr resolvers, Nostr relays, WebSocket relays, or SOCKS5 proxies, your use of those services is subject to those operators' terms and availability. We do not control, endorse, or guarantee third-party relays.
- **Lawful Use**: You are responsible for complying with all applicable local, national, and international laws when using Kybercall, including any laws governing recording consent, cryptography export/import, or network usage in your jurisdiction.

---

## 4. Independent Project & Third-Party Trademarks

Kybercall is an independent open-source project and is **not affiliated with, sponsored by, or endorsed by** Signal Technology Foundation (`signalapp/libsignal`), n0 / Iroh (`iroh`), or any relay or protocol provider whose open-source libraries or public infrastructure Kybercall interoperates with. All third-party trademarks belong to their respective owners.

---

## 5. No Warranty & Limitation of Liability

Consistent with Sections 15 and 16 of the GNU AGPLv3:

- **NO WARRANTY**: Kybercall is provided **"AS IS"**, without warranty of any kind, express or implied, including but not limited to warranties of merchantability, fitness for a particular purpose, uninterrupted availability, or freedom from defects.
- **SECURITY AUDIT NOTICE**: While Kybercall is built on battle-tested cryptographic primitives (`signalapp/libsignal` v0.110.0, RFC 9605 SFrame, AES-256-GCM, SQLCipher, and Iroh QUIC TLS 1.3), the application as a whole has **not** yet undergone a formal paid third-party cryptographic audit. Use prudent operational security commensurate with your threat model.
- **LIMITATION OF LIABILITY**: To the maximum extent permitted by applicable law, the authors and contributors of Kybercall shall not be liable for any direct, indirect, incidental, special, consequential, or punitive damages, loss of data, or inability to communicate arising out of or relating to the use or inability to use Kybercall.

---

## 6. Updates to These Terms

Material updates to these Terms will be committed transparently to the public repository at https://github.com/FelicianoEJ/Kybercall. Continued use of updated releases constitutes acceptance of the revised Terms.
