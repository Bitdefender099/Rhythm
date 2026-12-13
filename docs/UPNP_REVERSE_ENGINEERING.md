# UPnP/DLNA reverse-engineering notes (compatibility research)

This document records behavioral observations from the supplied Neutron and Symfonium APK analysis artifacts. No proprietary decompiled implementation is copied into Rhythm; the implementation is an independent GPL-compatible design.

## Neutron

The Neutron APK's Java layer is largely a JNI façade (com.neutroncode.mp.NeutronMP); the actual player/DSP implementation resides in the native libneutronmp.so library. The native binary contains these UPnP/output and DSP configuration identifiers:

- PresetBindUPNP alongside PresetBindSpeaker, PresetBindJack, PresetBindA2DP, PresetBindHDMI, and PresetBindUSB in common EQ settings.
- UPnPStreamSizeType and UPnPDMR in playback/network settings.
- A UPnP/DLNA output-driver label, LPCM, and a separate UPnP device-properties event.

The presence of PresetBindUPNP in EQ preset binding settings is strong evidence that Neutron treats UPnP as an output target with device-specific EQ preset binding, rather than merely sending the original media file to a renderer. The native implementation is stripped/obfuscated in the APK, so the exact internal DSP-to-network callback and PCM framing are not recoverable from Java decompilation alone.

## Symfonium

The decompiled Symfonium build exposes a renderer abstraction and a UPnP renderer controller:

- UPnPRendererLocator discovers devices and reads UPnP services/capabilities, including AVTransport, RenderingControl, and protocol information.
- UPnPRenderer issues SetAVTransportURI, Play, Stop, seek/volume, and gapless-next actions.
- A local HTTP streaming server is created by WebServerManager (tud) using a ServerSocket-based StreamingServer (pud). The server maps media to local URLs and has a transcode.stream endpoint.
- The UPnP metadata builder publishes the HTTP URL in DIDL-Lite metadata.
- The DLNA protocol-info helper recognizes LPCM MIME variants such as audio/L16, including 44.1 kHz stereo, and WAV/FLAC/AAC profiles. It emits the corresponding DLNA profile/operation flags.

Symfonium also stores per-playback-device audio-processing configuration, and its renderer pipeline is coordinated separately from the UPnP SOAP controller. However, because parts of the obfuscated streaming/transcoding path are not decompiled cleanly, this artifact alone does not prove that every Symfonium EQ/DSP stage is applied to every UPnP stream. We should not claim that until the stream producer is traced end-to-end.

## Design implication for Rhythm

The useful Neutron lesson is the output-device model: UPnP must be a first-class audio output target so the active DSP/EQ profile is bound to it. The useful Symfonium lesson is the transport layer: discover renderer capabilities, expose a phone-hosted HTTP stream, negotiate a supported PCM/container format, then send that URL through AVTransport.

Rhythm already has its DSP processors in Media3's AudioProcessorChain. The clean integration point is a dedicated network output/tap at the end of that same chain (after the EQ, bass/spatial/ViPER stages and playback-rate processor), with a bounded PCM queue and a local HTTP server. The network route must consume those processed samples; it must not call the existing original-file URL path. Renderer capability negotiation should prefer a compatible LPCM format (initial target: 44.1 kHz, stereo, signed 16-bit PCM) and fall back only to a documented transcoding path.

The existing DlnaClient.kt is only the discovery/AVTransport control layer; it is not yet wired to the PCM producer or the app UI. Sony BDV-E880 compatibility still requires testing against the actual device.

## Sony BDV-E880 format evidence

The official Sony BDV-E880 operating instructions list these music file types (page 69 of the English manual / page 69 of the French edition):

- LPCM `.wav`: listed without the DLNA-exclusion footnote; this is the safest documented network target.
- WMA9 Standard `.wma`: listed without the DLNA-exclusion footnote; potentially supported over DLNA, but not used for the real-time PCM route.
- MP3 `.mp3` and AAC `.m4a`: the manual marks these with footnote 5, which explicitly says those formats are not played via DLNA.
- DRM-protected and lossless-compressed variants are excluded by other footnotes.

Sony's BDV-E880 specifications identify PC streaming via DLNA for audio/video/photo and list LPCM (.wav), MP3, WMA9 and AAC at the product level. The more detailed operating manual's footnote 5 excludes AAC from DLNA, while MP3, WMA9 and LPCM remain listed without that exclusion. Rhythm deliberately targets WAV/LPCM for a processed PCM stream. The manual does not publish an explicit DLNA WAV bit-depth/sample-rate matrix or a definitive HTTP MIME string. It separately documents 2-channel LPCM up to 48 kHz on the optical/coaxial digital inputs and up to 96 kHz on HDMI; those input figures must not be misrepresented as a DLNA-specific guarantee.

Official sources:
- Sony BDV-E880 manuals: https://www.sony.com/electronics/support/product/bdv-e880/manuals
- Official operating-instructions PDF (Sony-hosted): https://www.sony.com/electronics/support/res/manuals/BQ20/ebbf8ae0c4eb06d0ed67afadd759eb1a/BQ201742M.pdf
- Sony BDV-E880 specifications: https://www.sony.ie/electronics/support/sound-bars-home-theater-systems-blu-ray-home-theater-systems/bdv-e880/specifications

## Rhythm implementation in this branch

The DLNA output path now taps the actual Media3 AudioSink buffer after Rhythm's AudioProcessorChain. This is downstream of the existing downmix, sample-rate cap, ReplayGain, parametric EQ, bass, spatial, mono, ViPER, deck EQ, haptics tap and Sonic playback-rate processing. It therefore streams the PCM rendered by Rhythm rather than opening or re-serving the original media URI.

The tap:
- observes only bytes accepted by the AudioSink, avoiding duplicate copies when Media3 retries a partially consumed buffer;
- converts supported PCM encodings (8/16/24/32-bit integer and float) to signed 16-bit stereo little-endian WAV;
- downsamples rates above 48 kHz to 48 kHz and otherwise preserves the sink rate;
- uses a bounded queue; on overflow it drops the oldest chunk rather than blocking Media3's render thread;
- disables audio offload while the network PCM route is active, because offload bypasses the decoded PCM sink callback;
- mutes local AudioTrack output while the DLNA route is active and restores its previous volume when stopped.

A phone-hosted HTTP endpoint serves a streaming WAV response and the app sends its URL through UPnP AVTransport. The settings page exposes renderer discovery, stream/stop controls, and a timestamped Copy Log diagnostic view. ConnectionManager GetProtocolInfo is queried and logged when the renderer advertises that service.

## Compatibility limits to verify on the physical receiver

Sony's public manual does not specify the DLNA server's accepted MIME/protocolInfo tuple, WAV bit depth, or streaming-transfer behavior (chunked HTTP versus fixed-length files). Rhythm currently advertises `audio/wav` and serves 16-bit stereo WAV using an HTTP chunked response. This is an informed compatibility target, not a verified BDV-E880 hardware result. The first physical test should confirm whether the receiver accepts the HTTP streaming WAV resource; if it rejects the URI, the copied in-app log will expose its AVTransport SOAP fault and ConnectionManager Sink protocol list. A finite seekable WAV file served with Content-Length may be needed if this older renderer rejects chunked streaming.

