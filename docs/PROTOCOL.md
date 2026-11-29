# LightSound protocol proposal (Stage 1 draft)

**Status: awaiting owner approval.** This draft defines the Stage 1 file metadata and symbol
packets. It does not define screen cells or image frames; those belong to later stages.

## Fountain-code choice

| Option | License and package size | Fit |
|---|---|---|
| Existing `com.gorunjinian:bcur-kotlin:1.0.5` | MIT. JVM artifact is 195,647 bytes; project README says no external dependencies (Kotlin standard library is required). | Already has a pure Kotlin fountain encoder/decoder, but targets BC-UR multipart QR data and has little project adoption. Adapting it still needs LightSound’s own session and packet format. |
| Implement LT in `:protocol` | No new dependency or third-party code license. Final bytecode size will be measured after implementation. | Fits the custom ESI and symbol format directly. Adds implementation and test work; actual recovery overhead is unknown until measured. |

The library facts above were checked against its [Maven Central metadata](https://central.sonatype.com/artifact/com.gorunjinian/bcur-kotlin), [project README and MIT license](https://github.com/gorunjinian/bcur-kotlin), and the repository artifact response. No dependency has been added.

**Proposal:** implement a binary LT fountain code in pure Kotlin, using a deterministic
generator from the session parameters and encoding-symbol ID (ESI). Keep the code behind a
small interface so the implementation can be replaced later. The test report will measure
overhead instead of assuming a target.

## Wire conventions

- Integers use unsigned network byte order (big-endian).
- `u8`, `u16`, `u32`, and `u64` mean fixed-width unsigned integers.
- The packet types are `0` for session header and `1` for encoded data symbol.
- CRC is CRC-32/ISO-HDLC (the standard reflected CRC-32 used by `java.util.zip.CRC32`), stored
  as a big-endian `u32`. Each CRC covers every preceding byte in its packet.
- The SHA-256 field is the digest of the complete file bytes before symbol padding.
- All data symbols have the fixed `symbol_size` from the session header. The last source symbol
  is zero-padded; `file_size` identifies the real byte count.

## Session-header packet (type 0)

The `header_length` counts the complete packet including the CRC and both variable-length
strings. The proposed fixed part is 78 bytes; current limits make the packet smaller than
1,300 bytes.

| Field | Size | Meaning |
|---|---:|---|
| Magic | 4 | ASCII `LSND` |
| Version | u8 | Protocol version, initially `1` |
| Type | u8 | `0` |
| Header length | u16 | Total packet bytes, including CRC |
| Session ID | u32 | Random session identifier |
| File size | u64 | Original file bytes |
| Symbol size | u16 | Fixed payload bytes per source/encoded symbol |
| Source count `K` | u32 | `ceil(file_size / symbol_size)`; zero for an empty file |
| Fountain code ID | u8 | `1` proposed for LightSound LT; `2` reserved for BC-UR |
| Code parameter version | u8 | Version of the deterministic degree/selection rules |
| Fountain seed | u32 | Session-level seed used with each ESI |
| Compression preset ID | u8 | `0` means no compression in Stage 1 |
| Grid columns | u16 | Reserved Stage 1 metadata; `0` until a display profile exists |
| Grid rows | u16 | Reserved Stage 1 metadata; `0` until a display profile exists |
| Bits per cell | u8 | Reserved Stage 1 metadata; `0` until a display profile exists |
| Border layout ID | u8 | Reserved Stage 1 metadata; `0` until a display profile exists |
| File-name byte length | u16 | UTF-8 byte count, at most 1,024 |
| MIME byte length | u8 | ASCII byte count, at most 127 |
| SHA-256 | 32 | Digest of the original file |
| File name | variable | UTF-8 bytes, no path components |
| MIME type | variable | ASCII bytes |
| CRC-32 | 4 | CRC of every preceding header byte |

The `fountain_code_id` value is a proposal. It must identify one exact algorithm and parameter
set before implementation; receivers must reject unknown IDs and parameter versions.

## Encoded-symbol packet (type 1)

| Field | Size | Meaning |
|---|---:|---|
| Magic | 4 | ASCII `LSND` |
| Version | u8 | Must match the session header |
| Type | u8 | `1` |
| Session ID | u32 | Must match the session header |
| ESI | u32 | Encoded-symbol identifier; determines its coefficient set |
| Payload | `symbol_size` | One encoded symbol |
| CRC-32 | 4 | CRC of every preceding symbol-packet byte |

A bad CRC, wrong session, malformed length, or unsupported version is rejected as an erasure.
Duplicate ESIs are ignored. Stage 1's simulated channel will model drops, duplicates, reorder,
and corruption before packets reach the decoder.

## Approval requested

Please approve or edit both choices before the dependent code is written:

1. **Fountain code:** implement our own LT code (proposal), or use the existing MIT BC-UR
   Kotlin library (195,647-byte JVM artifact).
2. **Packet layout:** approve this draft, or provide changes to the header/symbol fields.
