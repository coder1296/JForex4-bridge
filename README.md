# JForex4 HTTP Bridge

A lightweight HTTP bridge for JForex4 (Dukascopy) that exposes historical market data (bars and ticks) via a simple REST API. Drop the compiled strategy into JForex4, start it, and query market data from any HTTP client.

## Features

- **REST endpoints**: `/health`, `/bars`, `/ticks`
- **Bar data**: OHLCV with configurable period, count, and time range
- **Tick data**: Bid/ask prices and volumes with configurable time range
- **Configurable instruments**: Forex, metals, indices, energy, and crypto instruments supported
- **Lightweight**: Uses Java's built-in `HttpServer` — no external web framework required

## Endpoints

### `GET /health`

Check if the bridge is running.

**Response**
```json
{"status":"ok","running":true}
```

### `GET /bars`

Fetch historical OHLCV bars.

**Query Parameters**

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `instrument` | string | Yes | — | Instrument symbol (e.g. `EURUSD`, `XAUUSD`, `US30`) |
| `period` | int | No | `5` | Bar period in minutes (1, 5, 15, 30, 60, 240, 1440) |
| `count` | int | No | `1000` | Maximum number of bars to return |
| `from` | string | No | — | Start time (`YYYY-MM-DD` or ISO 8601) |
| `to` | string | No | — | End time (`YYYY-MM-DD` or ISO 8601) |

**Response**
```json
[
  {"time":1672531200000,"open":1.0623,"high":1.0631,"low":1.0619,"close":1.0627,"volume":1245},
  ...
]
```

### `GET /ticks`

Fetch historical tick data.

**Query Parameters**

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `instrument` | string | Yes | — | Instrument symbol |
| `from` | string | No | — | Start time (`YYYY-MM-DD` or ISO 8601) |
| `to` | string | No | — | End time (`YYYY-MM-DD` or ISO 8601) |

**Response**
```json
[
  {"time":1672531200000,"bid":1.0623,"ask":1.0625,"bidVolume":1.2,"askVolume":1.5},
  ...
]
```

## Supported Instruments

**Forex majors**: EURUSD, GBPUSD, USDJPY, USDCHF, AUDUSD, NZDUSD, USDCAD, EURCHF, EURJPY, GBPJPY

**Metals**: XAUUSD, XAGUSD

**Indices**: US30, NAS100, USA500, GER40, UK100, FRA40, AUS200, JPN225

**Energy**: USOIL, UKOIL

**Crypto**: BTCUSD, ETHUSD

## Deployment

1. Build the JAR (or use the prebuilt `jforex-bridge.jar`)
2. Open JForex4
3. Add the JAR to the Strategies folder
4. Start the strategy
5. The HTTP server starts on `http://127.0.0.1:8080`

**Example:**
```bash
curl "http://127.0.0.1:8080/health"
curl "http://127.0.0.1:8080/bars?instrument=EURUSD&period=5&count=100&from=2023-01-01&to=2023-01-31"
curl "http://127.0.0.1:8080/ticks?instrument=XAUUSD&from=2023-01-01&to=2023-01-02"
```

## Building from Source

Requires the Dukascopy JForex4 API JAR (`jforex-api-*.jar`) on the classpath.

```bash
javac -cp lib/jforex-api-4.9.8.jar -d build src/com/luna/bridge/*.java
jar cf jforex-bridge.jar -C build .
```

## Security Note

The HTTP server binds to all network interfaces on port 8080 and does not implement authentication. For production use, restrict access via firewall or run behind a reverse proxy with authentication.

## License

MIT
