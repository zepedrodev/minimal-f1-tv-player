# minimal-f1-tv-player

A minimal F1 TV player for Android phones and Android TV. 

This project is non-commercial, and completely independent from Formula 1, F1 TV, and their associated companies and brands. It is not affiliated with, endorsed by, or sponsored by them.

It plays a single active stream. That keeps the player light enough for older devices with lower-performance CPUs, where video and audio from the official app stutter.

This is just a video player. You need your own paid F1 TV subscription and this app does not circumvent that in any way, or strip DRM. Encrypted streams play through the device's Widevine DRM.

Sign-in uses the F1 website directly. Your credentials are sent only to F1. The app stores the authentication cookies and tokens from that sign-in and uses them to request content on your behalf.

## Performance

Chip in use is the share of a 4-core processor while that picture was on screen. 100% means all four cores are busy.

| Run | Picture | Chip in use |
|---|---|---|
| Official F1 app, tiled player, live | Tiled | 93% |
| Phone cast, live | Cast | 71% |
| This app, practice replay | Single stream | 39–42% |
| This app, live, 720p | 1280×720, scaled to the panel | 62% |
| This app, live, 1080p | 1920×1080, native | 54% |
