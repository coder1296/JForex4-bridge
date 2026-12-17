package com.luna.bridge;

import com.dukascopy.api.*;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;
import java.time.Instant;

/**
 * JForex4 HTTP Bridge Strategy
 * 
 * Wraps IHistory.getBars() / getTicks() via Java's built-in HttpServer.
 * Expose endpoints:
 *   GET /health
 *   GET /bars?instrument=EURUSD&period=5&count=1000&from=2023-01-01&to=2023-01-31
 *   GET /ticks?instrument=EURUSD&from=2023-01-01&to=2023-01-31
 * 
 * Deploy: Drop this JAR into JForex4's strategies folder, start the strategy,
 * then call from Python: http://127.0.0.1:8080/bars?...
 */
public class JForexBridgeStrategy implements IStrategy {

    private HttpServer httpServer;
    private IContext context;
    private IHistory history;
    private boolean running = false;

    // Map string symbols to JForex Instrument enums (actual names from API)
    private static final Map<String, Instrument> INSTRUMENT_MAP = new HashMap<>();
    static {
        // FX Majors
        INSTRUMENT_MAP.put("EURUSD", Instrument.EURUSD);
        INSTRUMENT_MAP.put("GBPUSD", Instrument.GBPUSD);
        INSTRUMENT_MAP.put("USDJPY", Instrument.USDJPY);
        INSTRUMENT_MAP.put("USDCHF", Instrument.USDCHF);
        INSTRUMENT_MAP.put("AUDUSD", Instrument.AUDUSD);
        INSTRUMENT_MAP.put("NZDUSD", Instrument.NZDUSD);
        INSTRUMENT_MAP.put("USDCAD", Instrument.USDCAD);
        INSTRUMENT_MAP.put("EURCHF", Instrument.EURCHF);
        INSTRUMENT_MAP.put("EURJPY", Instrument.EURJPY);
        INSTRUMENT_MAP.put("GBPJPY", Instrument.GBPJPY);
        
        // Metals
        INSTRUMENT_MAP.put("XAUUSD", Instrument.XAUUSD);
        INSTRUMENT_MAP.put("XAGUSD", Instrument.XAGUSD);
        
        // Indices
        INSTRUMENT_MAP.put("US30", Instrument.USA30IDXUSD);
        INSTRUMENT_MAP.put("NAS100", Instrument.USATECHIDXUSD);
        INSTRUMENT_MAP.put("USA500", Instrument.USA500IDXUSD);
        INSTRUMENT_MAP.put("GER40", Instrument.DEUIDXEUR);
        INSTRUMENT_MAP.put("UK100", Instrument.GBRIDXGBP);
        INSTRUMENT_MAP.put("FRA40", Instrument.FRAIDXEUR);
        INSTRUMENT_MAP.put("AUS200", Instrument.AUSIDXAUD);
        INSTRUMENT_MAP.put("JPN225", Instrument.JPNIDXJPY);
        
        // Energy
        INSTRUMENT_MAP.put("USOIL", Instrument.LIGHTCMDUSD);  // WTI crude
        INSTRUMENT_MAP.put("UKOIL", Instrument.BRENTCMDUSD);  // Brent crude
        
        // Crypto
        INSTRUMENT_MAP.put("BTCUSD", Instrument.BTCUSD);
        INSTRUMENT_MAP.put("ETHUSD", Instrument.ETHUSD);
    }

    // Map period minutes to JForex Period enum
    private static final Map<Integer, Period> PERIOD_MAP = new HashMap<>();
    static {
        PERIOD_MAP.put(1, Period.ONE_MIN);
        PERIOD_MAP.put(5, Period.FIVE_MINS);
        PERIOD_MAP.put(15, Period.FIFTEEN_MINS);
        PERIOD_MAP.put(30, Period.THIRTY_MINS);
        PERIOD_MAP.put(60, Period.ONE_HOUR);
        PERIOD_MAP.put(240, Period.FOUR_HOURS);
        PERIOD_MAP.put(1440, Period.DAILY);
    }

    @Override
    public void onStart(IContext context) throws JFException {
        this.context = context;
        this.history = context.getHistory();

        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(8080), 0);
            server.createContext("/health", new HealthHandler());
            server.createContext("/bars", new BarsHandler());
            server.createContext("/ticks", new TicksHandler());
            server.setExecutor(Executors.newFixedThreadPool(4));
            server.start();
            this.httpServer = server;
            this.running = true;

            context.getConsole().getOut().println("[JForexBridge] HTTP server started on port 8080");
        } catch (Exception e) {
            context.getConsole().getErr().println("[JForexBridge] Failed to start HTTP server: " + e.getMessage());
            e.printStackTrace();
        }
    }

    @Override
    public void onStop() throws JFException {
        running = false;
        if (httpServer != null) {
            httpServer.stop(0);
        }
        context.getConsole().getOut().println("[JForexBridge] HTTP server stopped");
    }

    @Override
    public void onTick(Instrument instrument, ITick tick) throws JFException {
        // Not used for bridge
    }

    @Override
    public void onBar(Instrument instrument, Period period, IBar askBar, IBar bidBar) throws JFException {
        // Not used for bridge
    }

    @Override
    public void onMessage(IMessage message) throws JFException {
        // Not used for bridge
    }

    @Override
    public void onAccount(IAccount account) throws JFException {
        // Not used for bridge
    }

    // ==================== HTTP Handlers ====================

    class HealthHandler implements HttpHandler {
        public void handle(HttpExchange exchange) throws IOException {
            String response = "{\"status\":\"ok\",\"running\":" + running + "}";
            sendResponse(exchange, 200, response);
        }
    }

    class BarsHandler implements HttpHandler {
        public void handle(HttpExchange exchange) throws IOException {
            try {
                Map<String, String> params = parseQuery(exchange.getRequestURI().getQuery());
                String symbol = params.get("instrument");
                int periodMin = Integer.parseInt(params.getOrDefault("period", "5"));
                int count = Integer.parseInt(params.getOrDefault("count", "1000"));
                String fromStr = params.get("from");
                String toStr = params.get("to");

                Instrument inst = INSTRUMENT_MAP.get(symbol);
                if (inst == null) {
                    sendResponse(exchange, 400, "{\"error\":\"Unknown instrument: " + symbol + "\"}");
                    return;
                }

                Period period = PERIOD_MAP.get(periodMin);
                if (period == null) {
                    sendResponse(exchange, 400, "{\"error\":\"Unsupported period: " + periodMin + " min\"}");
                    return;
                }

                OfferSide side = OfferSide.BID;
                Filter filter = Filter.ALL_FLATS;

                long fromMs = 0;
                long toMs = Long.MAX_VALUE;
                if (fromStr != null) fromMs = parseIsoMs(fromStr);
                if (toStr != null) toMs = parseIsoMs(toStr);

                // Fetch bars from JForex history using Filter + timestamps
                List<IBar> bars = history.getBars(inst, period, side, filter, fromMs, toMs);

                if (bars == null || bars.isEmpty()) {
                    sendResponse(exchange, 200, "[]");
                    return;
                }

                // Limit to count bars (most recent)
                if (bars.size() > count) {
                    bars = bars.subList(bars.size() - count, bars.size());
                }

                // Build JSON response
                StringBuilder json = new StringBuilder("[");
                for (int i = 0; i < bars.size(); i++) {
                    IBar bar = bars.get(i);
                    if (i > 0) json.append(",");
                    json.append("{");
                    json.append("\"time\":").append(bar.getTime()).append(",");
                    json.append("\"open\":").append(bar.getOpen()).append(",");
                    json.append("\"high\":").append(bar.getHigh()).append(",");
                    json.append("\"low\":").append(bar.getLow()).append(",");
                    json.append("\"close\":").append(bar.getClose()).append(",");
                    json.append("\"volume\":").append(bar.getVolume());
                    json.append("}");
                }
                json.append("]");

                sendResponse(exchange, 200, json.toString());
            } catch (Exception e) {
                sendResponse(exchange, 500, "{\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}");
                e.printStackTrace();
            }
        }
    }

    class TicksHandler implements HttpHandler {
        public void handle(HttpExchange exchange) throws IOException {
            try {
                Map<String, String> params = parseQuery(exchange.getRequestURI().getQuery());
                String symbol = params.get("instrument");
                String fromStr = params.get("from");
                String toStr = params.get("to");

                Instrument inst = INSTRUMENT_MAP.get(symbol);
                if (inst == null) {
                    sendResponse(exchange, 400, "{\"error\":\"Unknown instrument: " + symbol + "\"}");
                    return;
                }

                long fromMs = fromStr != null ? parseIsoMs(fromStr) : 0;
                long toMs = toStr != null ? parseIsoMs(toStr) : Long.MAX_VALUE;

                // JForex getTicks returns List<ITick> - chunk by days if large range
                List<ITick> ticks = new ArrayList<>();
                long currentFrom = fromMs;
                while (currentFrom < toMs) {
                    long chunkTo = Math.min(currentFrom + 24 * 60 * 60 * 1000, toMs); // 1 day chunks
                    List<ITick> chunk = history.getTicks(inst, currentFrom, chunkTo);
                    if (chunk != null) {
                        ticks.addAll(chunk);
                    }
                    currentFrom = chunkTo + 1;
                    if (chunk == null || chunk.isEmpty()) break;
                }

                if (ticks.isEmpty()) {
                    sendResponse(exchange, 200, "[]");
                    return;
                }

                // Sort by time
                ticks.sort(Comparator.comparingLong(ITick::getTime));

                // Build JSON response
                StringBuilder json = new StringBuilder("[");
                for (int i = 0; i < ticks.size(); i++) {
                    ITick tick = ticks.get(i);
                    if (i > 0) json.append(",");
                    json.append("{");
                    json.append("\"time\":").append(tick.getTime()).append(",");
                    json.append("\"bid\":").append(tick.getBid()).append(",");
                    json.append("\"ask\":").append(tick.getAsk()).append(",");
                    json.append("\"bidVolume\":").append(tick.getBidVolume()).append(",");
                    json.append("\"askVolume\":").append(tick.getAskVolume());
                    json.append("}");
                }
                json.append("]");

                sendResponse(exchange, 200, json.toString());
            } catch (Exception e) {
                sendResponse(exchange, 500, "{\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}");
                e.printStackTrace();
            }
        }
    }

    // ==================== Helpers ====================

    private void sendResponse(HttpExchange exchange, int code, String body) throws IOException {
        byte[] response = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(code, response.length);
        OutputStream os = exchange.getResponseBody();
        os.write(response);
        os.close();
    }

    private Map<String, String> parseQuery(String query) {
        Map<String, String> params = new HashMap<>();
        if (query == null) return params;
        for (String param : query.split("&")) {
            String[] pair = param.split("=", 2);
            if (pair.length == 2) {
                try {
                    params.put(java.net.URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                               java.net.URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
                } catch (Exception e) {
                    // ignore malformed params
                }
            } else if (pair.length == 1) {
                params.put(pair[0], "");
            }
        }
        return params;
    }

    private long parseIsoMs(String iso) throws Exception {
        // Accepts "2023-01-01" or "2023-01-01T00:00:00" or "2023-01-01T00:00:00Z"
        String s = iso.trim();
        if (s.length() == 10) s = s + "T00:00:00";
        if (!s.endsWith("Z") && s.contains("T")) s = s + "Z";
        Instant instant = Instant.parse(s);
        return instant.toEpochMilli();
    }
}