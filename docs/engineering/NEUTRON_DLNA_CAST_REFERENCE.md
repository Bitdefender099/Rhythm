# Neutron DLNA / Cast native audit — implementation notes for Rhythm

Audit input: `Neutron-Music-Player-2.23.3-Arm64-v8a(FarsRoid.com).apk`

APK SHA-256:
`7e7f1afa6a36d1ba76c3f37e9d8860da8ba840f36ecc7d39273c46fbe7858be9`

This is a reverse-engineering reference, not a dependency and not a claim that Rhythm
reproduces Neutron's proprietary implementation. The supplied APK is a third-party
repackaged distribution. Its signer identifies Neutron Code, but the available evidence
does not establish that this particular APK is an untouched official release. Its
1024-bit RSA signing certificate is also legacy-strength. Do not use it as a trusted
binary or copy its native libraries into Rhythm.

## Findings verified in the supplied APK

- The package is `com.neutroncode.mp`, version 2.23.3, and contains ARM64 native
  libraries. The five inspected native-library hashes match the accompanying audit.
- Java decompilation exposes 24 native declarations in `NeutronMP`. Disassembly of
  `JNI_OnLoad` in `libneutronmp.so` shows a `RegisterNatives` count of 23.
  `APPNotify` is referenced by decompiled service code but is absent from the native
  registration strings/table inspected. This is a DEX/native mismatch warning for this
  repack, not proof of the behavior of an official Neutron build.
- Native strings and cross-references support a UPnP/DLNA output path and a separate
  UPnP renderer/server path. The binary includes AVTransport / ConnectionManager-related
  identifiers, DIDL-Lite metadata fields, DLNA HTTP headers, and WAV/L16 plus several
  other media-format identifiers.
- Observed HTTP URL templates include live MP3, OGG, FLAC, WAV, and L-format stream
  endpoints. Their presence does not prove that every codec/profile is available in
  every runtime configuration.
- The native binary contains Google Cast v2-related discovery and media-control strings
  (including the Cast service type and launch/status/media-status vocabulary). This is
  evidence of a native Cast sender path, not proof that all Cast receivers or formats
  work. Rhythm already has its own Google Cast Sender integration; do not duplicate it
  with a second native sender.
- The binary contains DIDL-Lite title, artist, album, track-number, sample-rate,
  channel-count, and bit-depth metadata identifiers.
- No Sony-, Samsung-, or HiMedia-specific renderer-profile strings were found in the
  inspected Neutron binary. Neutron therefore provides no evidence for vendor-specific
  Sony compatibility rules.

## What Rhythm adopts

1. Keep the existing Rhythm player UI, Media3 playback path, DSP/EQ, Sonic processor,
   mmupnp discovery/control stack, and Google Cast Sender.
2. For DLNA, capture the final post-DSP PCM stream; do not send the source-file URI or
   bypass the active DSP chain.
3. Negotiate only implemented output formats actually advertised by the receiver's
   ConnectionManager `GetProtocolInfo` Sink list. Rhythm currently emits stereo PCM16
   WAV and stereo signed big-endian L16 only. It must not advertise MP3/AAC/FLAC merely
   because a receiver lists those formats.
4. Use `DLNA.ORG_CI=1` for the converted post-DSP representation and `OP=00` for
   this non-seekable live resource. Do not invent a Content-Length or byte-range response
   for an endless stream.
5. Retain correct DIDL-Lite title, artist, album, and track-number metadata. A successful
   SOAP command, HTTP GET, or AVTransport PLAYING state alone is not proof of audible
   playback; diagnostics must distinguish command acceptance, network delivery, and
   verified audio output.
6. Keep Cast v2 on Rhythm's existing Google Cast Sender SDK path. The Neutron audit is
   reference evidence only.

## Sony BDV evidence and policy

The Sony BDV-E880 / BDV-E980 / BDV-E380 operating manual lists LPCM `.wav` among
supported music formats and does not mark the LPCM row as excluded from DLNA. Sony's
support information for the BDV-E880 also lists DLNA PC audio streaming and LPCM WAV.
This supports trying an advertised WAV/LPCM profile first for Sony BDV receivers.

It does **not** establish a universal DLNA sample-rate / bit-depth matrix for every Sony
model. Rhythm therefore still treats the live `Sink` protocol list as authoritative,
and 48 kHz then 44.1 kHz as bounded empirical trials only where the advertised WAV
entry does not declare a rate. Do not assume every Sony receiver supports both rates.

## Remaining limits

- The Neutron binary audit does not establish exact DSP-stage placement, resampling
  behavior, dither, HTTP range/chunking semantics, or audible quality.
- Rhythm's resampler is linear interpolation, not a studio-grade reconstruction filter.
  PCM16 quantization now rounds symmetrically and saturates correctly, but no dither is
  currently applied.
- Sony/Samsung/HiMedia playback still requires physical receiver testing. A successful
  build or HTTP transfer does not establish that the receiver produces clean audible
  sound or displays metadata correctly.
