# Network audio output: DLNA and Google Cast

Rhythm keeps its existing music-player screens and exposes network outputs from the
existing playback device bottom sheet. There is no separate diagnostics page in the
normal navigation.

## Shared processed-audio path

Both network output paths use Rhythm's actual Media3 audio output after the configured
AudioProcessor chain. The app does not hand the original track URI to the receiver,
because that would bypass the local DSP chain.

The post-processor PCM tap feeds a bounded queue and a phone-hosted HTTP WAV stream.
The queue is bounded so a slow receiver cannot block the audio render thread. The
current compatibility profile converts supported sink PCM formats to signed
16-bit, stereo, little-endian LPCM at 48 kHz.

## Sony BDV-E880: DLNA / UPnP

The DLNA path uses SSDP discovery and UPnP AVTransport (SetAVTransportURI, Play and
Stop). The Sony BDV-E880 is documented as supporting PC streaming via DLNA and
LPCM WAV over DLNA. Rhythm therefore advertises a WAV resource rather than assuming
MP3/AAC support from the device's general file-format list.

Sony does not publish a definitive DLNA-specific WAV bit-depth/sample-rate matrix or
confirm that its renderer accepts indefinite chunked HTTP WAV streams. The 16-bit
stereo / 48 kHz stream is a conservative compatibility target, not a claim of
physical-device validation. If the receiver rejects the stream, test its
ConnectionManager Sink protocol list and HTTP behavior before changing the
advertised MIME type or transfer framing.

Official Sony references:
- https://www.sony.com/electronics/support/product/bdv-e880/manuals
- https://www.sony.ie/electronics/support/sound-bars-home-theater-systems-blu-ray-home-theater-systems/bdv-e880/specifications

## Google Cast

The Cast path uses Google's Android Sender SDK and Default Media Receiver. It is
available for devices that actually implement Google Cast; the BDV-E880 is a DLNA
renderer and is not represented as a Chromecast receiver. The sender loads the same
processed PCM WAV URL into the Cast session, so local Rhythm DSP remains in the
audio path.

Google documents WAV as a supported Cast container and LPCM for supported Cast
audio devices. Actual codec support still depends on the receiver model.

Official Google references:
- https://developers.google.com/cast/docs/android_sender
- https://developers.google.com/cast/docs/media

## Reference-app design lessons

Neutron documents UPnP/DLNA and Chromecast output with DSP retained. Symfonium
documents both renderer families and explains that renderer compatibility depends
on the receiver's accepted media formats and on whether the receiver can reach the
phone-hosted URL. Rhythm follows those architectural lessons without copying either
application's proprietary implementation or replacing Rhythm's user interface.

References:
- https://www.neutroncode.com/apps/player
- https://docs.symfonium.app/wiki/other/transcoding-engine/
- https://docs.symfonium.app/faq/casting-issues-with-chromecast/
