# mod-plugins — native sidecars for v2rayNG 1.7.33 Mod

Go sidecar binaries for the protocols Xray does not speak. Ported
from the 1.9.39 Mod line (`mod-plugins/`, same config interfaces),
plus Hysteria1 (new) and Hysteria2 (built from pinned upstream
source in CI, see below). Each sidecar is an executable named
`lib<name>.so`, launched by the app from `nativeLibraryDir`, reads
a JSON config file whose path is `argv[1]`, and exposes a loopback
SOCKS5 proxy (no auth; Xray is the only client). The app picks a
free port, writes `"listen":"127.0.0.1:<port>"` into the config,
points its Xray outbound at that port, and kills the process on
disconnect. Logs go to stdout/stderr. Binaries are built in CI by
`.github/scripts/build-plugins.sh` for arm64-v8a, armeabi-v7a,
x86_64 and x86 into `V2rayNG/app/libs/<abi>/`; never committed.

| Binary | Protocol | Core | UDP |
| --- | --- | --- | --- |
| `libssh.so` | SSH tunnel (direct-tcpip) | `golang.org/x/crypto/ssh` | no |
| `libawg.so` | WireGuard + AmneziaWG | `github.com/amnezia-vpn/amneziawg-go` netstack | yes |
| `libdnstt.so` | DNSTT DNS tunnel | dnstt client (CC0, adapted in `internal/dnsttclient`) | no |
| `libslipstream.so` | Slipstream DNS tunnel | `github.com/aminsaedi/dns-go-core` | no |
| `libhysteria1.so` | Hysteria1 (protocol v3) | mihomo `transport/hysteria` (see below) | yes |
| `libhysteria2.so` | Hysteria2 | upstream `apernet/hysteria` `./app` (see below) | yes |

DNSTT/Slipstream servers forward to one fixed upstream service, so
those sidecars chain the inner backend protocol (SOCKS5 / SSH /
Shadowsocks AEAD, see `internal/backend`) over tunnel streams.

## Config interfaces (Kotlin side must match exactly)

All fields are JSON; null/omitted optional fields are tolerated.

- **libssh**: `{"listen","server","port","user","password"?,"privateKey"?,"passphrase"?,"hostKey"?}`
  (`port` defaults to 22; `hostKey` is an OpenSSH `SHA256:...` pin,
  empty = TOFU + log).
- **libawg**: `{"listen","privateKey","publicKey","presharedKey"?,"endpoint","addresses":[],"dns"?,"mtu"?,"allowedIps"?,"keepalive"?,"reserved"?,"jc"?,"jmin"?,"jmax"?,"s1".."s4"?,"h1".."h4"?,"i1".."i5"?}`
  (keys base64 or hex; plain WireGuard = same config with no
  AmneziaWG params, `reserved` carries WARP bytes).
- **libdnstt**: `{"listen","domain","pubkey","resolverMode":"udp|doh|dot","resolver","inner":{...}}`
- **libslipstream**: `{"listen","domain","resolvers":[],"congestion"?:"bbr|dcubic","keepAliveMs"?,"cert"?,"inner":{...}}`
  (`cert` is accepted but cannot be enforced by dns-go-core yet;
  the sidecar logs that.)
- **inner** (dnstt/slipstream): `{"type":"socks|ssh|shadowsocks","user"?,"password"?,"privateKey"?,"passphrase"?,"method"?,"hostKey"?}`
- **libhysteria1** (exact interface agreed with the Kotlin side):
  ```json
  {"listen":"127.0.0.1:<port>","server":"host","port":443,
   "auth":"...","peer":"sni","insecure":true,"upMbps":0,
   "downMbps":0,"obfs":"...","alpn":["h3"],
   "protocol":"udp|wechat-video|faketcp"}
  ```
  Semantics/defaults: `auth` is the plain auth string (auth_str),
  sent as UTF-8 bytes (an extra optional `authBase64` is tolerated
  for binary auth, used only when `auth` is empty). Omitted/zero:
  `port` 443, `peer` = server host, `alpn` `["hysteria"]` (a
  single string is also accepted), `upMbps` 10 / `downMbps` 50
  (Hysteria1 requires non-zero rates), `protocol` `"udp"`
  (`"wechat"` also accepted). `insecure` omitted = false, so the
  app must pass its allowInsecure default explicitly.
  `protocol:"faketcp"` needs raw sockets/iptables and will fail at
  dial time on an unrooted phone (logged); udp/wechat-video are
  unprivileged. The client is lazy: the SOCKS port opens
  immediately, QUIC+auth happen on first dial, with reconnect.
- **libhysteria2** is the upstream Hysteria2 app, not a
  mod-plugins binary: launch as
  `libhysteria2.so --disable-update-check --config <file> --log-level warn client`
  with the upstream client config JSON
  (`{"server":"host:port","auth":"...","obfs":{...},"transport":{...},"bandwidth":{...},"socks5":{"listen":"127.0.0.1:<port>"},"tls":{"sni":"...","insecure":bool,"pinSHA256":"..."}}`),
  exactly as the 1.9.39 Mod line does.

## Hysteria2: pinned upstream source, built in CI

In the 1.9.39 line `hysteria/` is a git submodule
(`https://github.com/apernet/hysteria`) pinned at commit
`401ed5245d9bdfe0a35d629a8d977f256da07a75`, which is exactly tag
**`app/v2.6.1`**, and `libhysteria2.sh` builds `./app` per ABI
with NDK clang + `-Wl,-z,max-page-size=16384`. This repo does not
carry submodules or binaries, so `build-plugins.sh` shallow-clones
that tag in CI, verifies `HEAD` equals the pinned commit (fails
loudly otherwise), and builds `./app` the same way, stamping
`appVersion=v2.6.1` + `appCommit`. Same Hysteria2 the user tested
in the 1.9.39 line; bump tag+commit together in
`.github/scripts/build-plugins.sh`, deliberately. (Observed
codeload tarball of the pinned commit: sha256
`e67a3eec6aa28373fd1e445484c0f2e39ac5c45a549e13cff2d15bd32f92266b`;
the script uses clone+commit-verify instead, which does not
depend on GitHub tarball hash stability.)

## Hysteria1: why mihomo's client

The last upstream Hysteria1 release is
`github.com/apernet/hysteria/core v1.3.5` (2023-06). It cannot be
used here: it pins `quic-go v0.34`, whose qtls hack refuses to
build on Go >= 1.21 (verified locally), and CI builds with
Go 1.24. The maintained Hysteria1 client is **mihomo**'s
`transport/hysteria` (MetaCubeX/mihomo, GPL-3.0 — the same
licence as this app), pinned at **v1.19.36** in `go.mod` (with
`github.com/metacubex/quic-go
v0.61.1-0.20260727080200-2548683b76f4` and
`github.com/metacubex/tls v0.1.9`). It speaks the same wire
protocol (control-stream auth, brutal congestion, xplus obfs,
wechat-video, faketcp, port hopping). Only the
`transport/hysteria/...` packages are imported; Go module graph
pruning keeps the rest of mihomo out of the binary.

## Go version

`go.mod` says `go 1.24.4` because `amneziawg-go v0.2.19`
requires it; CI `GO_VERSION=1.24` (setup-go installs the latest
1.24.x patch) satisfies that. Do not lower the `go` line.

## Licences / notices

- This app and mihomo (`transport/hysteria`, Hysteria1 client):
  GPL-3.0.
- `internal/dnsttclient`: adapted from dnstt-client
  (https://www.bamsoftware.com/git/dnstt.git), CC0 1.0 Universal;
  per-file notices preserved.
- Hysteria2 (built from upstream source in CI): MIT
  (apernet/hysteria `LICENSE.md` in the cloned tree).
- Other Go dependencies keep their own licences in the module
  graph (amneziawg-go MIT, dns-go-core, x/crypto BSD, etc.).

## Local checks

```sh
go vet ./...
go test ./...
go build ./cmd/libssh ./cmd/libawg ./cmd/libdnstt \
         ./cmd/libslipstream ./cmd/libhysteria1
bash -n ../.github/scripts/build-plugins.sh
# One-ABI CI-script run (needs NDK r27 + Go 1.24):
BUILD_PLUGINS_ABIS=arm64-v8a ANDROID_NDK_HOME=/path/to/ndk \
  bash ../.github/scripts/build-plugins.sh
```
