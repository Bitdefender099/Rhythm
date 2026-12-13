# DLNA / UPnP integration notes

This fork now contains a small UPnP AVTransport client in
`app/src/main/java/chromahub/rhythm/app/infrastructure/cast/dlna/DlnaClient.kt`.
It can discover MediaRenderer devices over SSDP and issue SetAVTransportURI,
Play, and Stop commands.

## Important audio-path limitation

A DLNA renderer pulls a URL from the phone. Passing the original track URL/file
to a renderer does **not** preserve Rhythm's EQ, ViPER DSP, or other ExoPlayer
AudioProcessors: those processors run only in Rhythm's local playback pipeline.
To guarantee processed audio, the app needs a PCM tap/encoder after the DSP
processors and a local HTTP streaming server, plus a UI route that selects the
renderer. That end-to-end PCM bridge is not claimed by this initial protocol
layer. Do not label ordinary DLNA URL playback as DSP-preserving.

The implementation is independent of proprietary Symfonium/Neutron code.
