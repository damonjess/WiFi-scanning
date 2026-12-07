# WiFi Audit Kali sensor

A small, dependency-free HTTP service for a rooted Kali phone with an external
Wi-Fi adapter. It starts and stops fixed `airodump-ng` captures and serves the
resulting CSV/PCAP files to the WiFi Audit Android app.

It is deliberately **not** a generic shell. Only validated BSSID, channel,
interface, duration and label fields are accepted, and only one capture runs at
a time.

## Requirements

- Rooted Android phone running Kali NetHunter or a Kali chroot
- External adapter supported in monitor mode
- `aircrack-ng` (`airodump-ng`), `iw` and `ip`
- Python 3.10+

## Prepare the adapter

```bash
sudo airmon-ng start wlan1
iw dev
```

Use the resulting monitor interface, usually `wlan1mon`. If `iw dev` does not
show `type monitor`, do not start a capture yet.

## Run the sensor

```bash
python3 kali_sensor.py --host 0.0.0.0 --allow-lan
```

The first run creates a bearer token:

```bash
cat ~/.config/wifi-audit-sensor/token
```

Use a trusted LAN or a VPN such as Tailscale. The API is HTTP, not HTTPS; it is
token-protected but not encrypted in transit. Do not expose it to the internet.

## API

All endpoints except `/v1/health` require:

```http
Authorization: Bearer <token>
```

### Capabilities

```bash
curl -s -H "Authorization: Bearer $TOKEN" \
  http://KALI_IP:8765/v1/capabilities | python3 -m json.tool
```

Returns interfaces, monitor interfaces, installed tools, root status and the
current capture.

### Start a capture

```bash
curl -s -X POST \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "bssid": "AA:BB:CC:DD:EE:FF",
    "channel": 6,
    "interface": "wlan1mon",
    "duration_seconds": 300,
    "label": "home-ap"
  }' \
  http://KALI_IP:8765/v1/captures
```

The sensor runs:

```text
airodump-ng --bssid <bssid> --channel <channel> --band bg|a \
  --write <capture-dir>/<id>/capture --output-format pcap,csv \
  --write-interval 1 <interface>
```

Files appear in `~/wifi-audit-captures/<id>/`:

- `capture-01.csv` — access point and station tables
- `capture-01.pcap` — raw 802.11 frames
- `airodump.log` — tool output and errors

### List, inspect, download, stop

```bash
curl -s -H "Authorization: Bearer $TOKEN" http://KALI_IP:8765/v1/captures
curl -s -H "Authorization: Bearer $TOKEN" http://KALI_IP:8765/v1/captures/<id>
curl -s -H "Authorization: Bearer $TOKEN" \
  -o capture.csv http://KALI_IP:8765/v1/captures/<id>/files/capture-01.csv
curl -s -X POST -H "Authorization: Bearer $TOKEN" \
  http://KALI_IP:8765/v1/captures/<id>/stop
```

Captures stop automatically after `duration_seconds` (10–3600). A manual stop
sends `SIGINT` so `airodump-ng` flushes its files.

## Security and authorization

- The API binds to `127.0.0.1` by default. `--allow-lan` is required for any
  non-loopback address.
- The token file is mode `0600`; do not commit it or paste it into logs.
- No arbitrary command endpoint exists. Do not add one.
- Only capture networks you own or have written permission to test. Active
  injection, WPS attacks and handshake cracking are intentionally out of scope
  for this version.

## Tests

```bash
cd tools/kali-sensor
python3 -m unittest -v
```

The tests do not need root, an adapter or `airodump-ng`.

## App integration (next)

The Android capture inbox will read this layout:

- `capture.json` — capture metadata
- `capture-01.csv` — AP/station table
- `capture-01.pcap` — frames for later probe/deauth analysis

The app will import through Android's document picker, so files can also be
transferred manually when the sensor is not reachable.

When the app talks to the sensor directly, Android 9+ blocks cleartext HTTP by
default. The client will need a network-security-config exception scoped to the
private sensor address (or a TLS terminator in front of the sensor). Do not add
a blanket `usesCleartextTraffic="true"`.
