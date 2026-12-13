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
