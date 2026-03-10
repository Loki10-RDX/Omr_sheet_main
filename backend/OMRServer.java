import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpExchange;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.regex.*;

/**
 * Professional OMR Sheet Scanner – Java HTTP Server
 * ==================================================
 * Endpoints:
 * POST /api/analyze — Upload OMR image (+ optional answer key) → returns
 * analysis JSON
 * POST /api/answer-key — Store answer key for an exam in DB
 * GET /api/answer-key — Retrieve answer key (query: ?exam_id=xxx)
 * GET /api/results — List all results (query: ?register_no=xxx optional)
 * OPTIONS * — CORS preflight
 *
 * Requires: mysql-connector-java-X.X.X.jar in the same folder.
 * Compile : javac -cp ".;mysql-connector-java.jar" OMRServer.java
 * Run : java -cp ".;mysql-connector-java.jar" OMRServer
 */
public class OMRServer {

    // ──────────────────────────────────────────────────────────────
    // CONFIG (edit to match your environment)
    // ──────────────────────────────────────────────────────────────
    static final int PORT = 8081;
    static final String DB_URL = "jdbc:mysql://localhost:3306/omr_db?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true";
    static final String DB_USER        = "root";
    static final String DB_PASS        = "root";          // change if MySQL has a password
    static final String PYTHON_CMD     = "python";
    static final String ANALYZER_PATH  = "analyzer.py";
    static final String LAYOUT_PATH    = "layout.json";

    // ──────────────────────────────────────────────────────────────
    // MAIN
    // ──────────────────────────────────────────────────────────────
    public static void main(String[] args) throws Exception {
        // Initialise DB (creates tables if missing)
        DBHelper.initDB();

        HttpServer server = HttpServer.create(new InetSocketAddress(PORT), 0);
        server.createContext("/api/analyze", new AnalyzeHandler());
        server.createContext("/api/answer-key", new AnswerKeyHandler());
        server.createContext("/api/results", new ResultsHandler());
        server.createContext("/", new StaticFileHandler());
        server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(10));
        server.start();

        System.out.println("===========================================");
        System.out.println("  OMR Scanner Server started on port " + PORT);
        System.out.println("  Frontend: http://localhost:" + PORT + "/");
        System.out.println("  API base: http://localhost:" + PORT + "/api/");
        System.out.println("===========================================");
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // /api/analyze – POST
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    static class AnalyzeHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            CORSUtil.addHeaders(ex);
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                sendJson(ex, 405, "{\"error\":\"Method not allowed\"}");
                return;
            }

            try {
                // ── Parse multipart body ───────────────────────────────────
                String contentType = ex.getRequestHeaders().getFirst("Content-Type");
                Map<String, Object> parts = MultipartParser.parse(
                        ex.getRequestBody(), contentType);

                byte[] imageBytes = (byte[]) parts.get("image");
                if (imageBytes == null || imageBytes.length == 0) {
                    sendJson(ex, 400, "{\"error\":\"No image field in request\"}");
                    return;
                }

                String examId = strPart(parts, "exam_id", "");
                String answerJson = strPart(parts, "answer_key", "");

                // ── Save image to temp file ────────────────────────────────
                Path tmpImage = Files.createTempFile("omr_", ".png");
                Files.write(tmpImage, imageBytes);

                // ── Resolve answer key ─────────────────────────────────────
                // Priority: 1) sent directly in request 2) look up DB by exam_id
                if (answerJson.isEmpty() && !examId.isEmpty()) {
                    String dbKey = DBHelper.getAnswerKey(examId);
                    if (dbKey != null)
                        answerJson = dbKey;
                }

                Path tmpKey = null;
                if (!answerJson.isEmpty()) {
                    tmpKey = Files.createTempFile("omr_key_", ".json");
                    Files.writeString(tmpKey, answerJson, StandardCharsets.UTF_8);
                }

                // ── Call Python analyzer ───────────────────────────────────
                String pythonResult = PythonRunner.run(
                        tmpImage.toAbsolutePath().toString(),
                        tmpKey != null ? tmpKey.toAbsolutePath().toString() : null,
                        LAYOUT_PATH);

                // Cleanup temp files
                Files.deleteIfExists(tmpImage);
                if (tmpKey != null)
                    Files.deleteIfExists(tmpKey);

                if (pythonResult == null || pythonResult.isEmpty()) {
                    sendJson(ex, 500, "{\"error\":\"Analyzer returned empty result\"}");
                    return;
                }

                // ── Parse result and save to DB ────────────────────────────
                Map<String, String> parsed = JsonUtil.parseFlat(pythonResult);
                String registerNo = parsed.getOrDefault("register_no", "UNKNOWN");
                String scoreStr = parsed.getOrDefault("score", "0");

                if (!examId.isEmpty()) {
                    DBHelper.saveResult(registerNo, examId, pythonResult, scoreStr);
                }

                sendJson(ex, 200, "{\"success\":true,\"data\":" + pythonResult + "}");

            } catch (Exception e) {
                System.err.println("[Server] Error in /api/analyze: " + e.getMessage());
                e.printStackTrace();
                sendJson(ex, 500, "{\"error\":\"" + escapeJson(e.getMessage()) + "\"}");
            }
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // /api/answer-key – POST / GET
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    static class AnswerKeyHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            CORSUtil.addHeaders(ex);
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(204, -1);
                return;
            }

            try {
                if ("POST".equalsIgnoreCase(ex.getRequestMethod())) {
                    // Accept JSON body: {"exam_id":"...", "subject":"...", "answers":{"1":"A",...}}
                    String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);

                    Map<String, String> parsed = JsonUtil.parseFlat(body);
                    String examId = parsed.getOrDefault("exam_id", "");
                    String subject = parsed.getOrDefault("subject", "");

                    // Extract answers object from body
                    String answersJson = JsonUtil.extractObject(body, "answers");
                    if (examId.isEmpty() || answersJson.isEmpty()) {
                        sendJson(ex, 400, "{\"error\":\"exam_id and answers are required\"}");
                        return;
                    }

                    int count = JsonUtil.countKeys(answersJson);
                    DBHelper.saveAnswerKey(examId, subject, answersJson, count);
                    sendJson(ex, 200, "{\"success\":true,\"message\":\"Answer key saved for exam: " + examId + "\"}");

                } else if ("GET".equalsIgnoreCase(ex.getRequestMethod())) {
                    Map<String, String> params = parseQuery(ex.getRequestURI().getQuery());
                    String examId = params.getOrDefault("exam_id", "");

                    if (examId.isEmpty()) {
                        // Return all exam IDs
                        String list = DBHelper.listExams();
                        sendJson(ex, 200, "{\"success\":true,\"exams\":" + list + "}");
                    } else {
                        String key = DBHelper.getAnswerKey(examId);
                        if (key == null) {
                            sendJson(ex, 404, "{\"error\":\"No answer key found for exam_id: " + examId + "\"}");
                        } else {
                            sendJson(ex, 200,
                                    "{\"success\":true,\"exam_id\":\"" + examId + "\",\"answers\":" + key + "}");
                        }
                    }
                } else {
                    sendJson(ex, 405, "{\"error\":\"Method not allowed\"}");
                }
            } catch (Exception e) {
                e.printStackTrace();
                sendJson(ex, 500, "{\"error\":\"" + escapeJson(e.getMessage()) + "\"}");
            }
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // /api/results – GET
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    static class ResultsHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            CORSUtil.addHeaders(ex);
            if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                sendJson(ex, 405, "{\"error\":\"Method not allowed\"}");
                return;
            }
            try {
                Map<String, String> params = parseQuery(ex.getRequestURI().getQuery());
                String registerNo = params.getOrDefault("register_no", "");
                String examId = params.getOrDefault("exam_id", "");

                String results = DBHelper.getResults(registerNo, examId);
                sendJson(ex, 200, "{\"success\":true,\"results\":" + results + "}");
            } catch (Exception e) {
                e.printStackTrace();
                sendJson(ex, 500, "{\"error\":\"" + escapeJson(e.getMessage()) + "\"}");
            }
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // Static file server (serves frontend/)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    static class StaticFileHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            String path = ex.getRequestURI().getPath();
            if (path.equals("/"))
                path = "/index.html";

            File file = new File("../frontend", path);
            if (!file.exists() || file.isDirectory()) {
                byte[] msg = "404 Not Found".getBytes();
                ex.sendResponseHeaders(404, msg.length);
                ex.getResponseBody().write(msg);
                ex.getResponseBody().close();
                return;
            }

            String mime = getMime(path);
            ex.getResponseHeaders().set("Content-Type", mime);
            byte[] bytes = Files.readAllBytes(file.toPath());
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.getResponseBody().close();
        }

        private String getMime(String path) {
            if (path.endsWith(".html"))
                return "text/html; charset=utf-8";
            if (path.endsWith(".css"))
                return "text/css; charset=utf-8";
            if (path.endsWith(".js"))
                return "application/javascript; charset=utf-8";
            if (path.endsWith(".png"))
                return "image/png";
            if (path.endsWith(".jpg") || path.endsWith(".jpeg"))
                return "image/jpeg";
            return "application/octet-stream";
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // DATABASE HELPER
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    static class DBHelper {

        private static Connection getConn() throws SQLException {
            return DriverManager.getConnection(DB_URL, DB_USER, DB_PASS);
        }

        static void initDB() {
            try (Connection con = getConn(); Statement st = con.createStatement()) {
                st.execute(
                        "CREATE TABLE IF NOT EXISTS answer_keys (" +
                                "  id INT AUTO_INCREMENT PRIMARY KEY," +
                                "  exam_id VARCHAR(100) NOT NULL UNIQUE," +
                                "  subject VARCHAR(200)," +
                                "  answers LONGTEXT NOT NULL," +
                                "  total_questions INT DEFAULT 0," +
                                "  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP" +
                                ")");
                st.execute(
                        "CREATE TABLE IF NOT EXISTS omr_results (" +
                                "  id INT AUTO_INCREMENT PRIMARY KEY," +
                                "  register_no VARCHAR(50) NOT NULL," +
                                "  exam_id VARCHAR(100)," +
                                "  full_result LONGTEXT," +
                                "  score INT DEFAULT 0," +
                                "  scanned_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP" +
                                ")");
                System.out.println("[DB] Tables ready.");
            } catch (Exception e) {
                System.err.println("[DB] Init error (MySQL not available?): " + e.getMessage());
            }
        }

        static void saveAnswerKey(String examId, String subject, String answers, int count) throws SQLException {
            String sql = "INSERT INTO answer_keys (exam_id, subject, answers, total_questions) " +
                    "VALUES (?, ?, ?, ?) " +
                    "ON DUPLICATE KEY UPDATE subject=VALUES(subject), " +
                    "answers=VALUES(answers), total_questions=VALUES(total_questions)";
            try (Connection con = getConn(); PreparedStatement ps = con.prepareStatement(sql)) {
                ps.setString(1, examId);
                ps.setString(2, subject);
                ps.setString(3, answers);
                ps.setInt(4, count);
                ps.executeUpdate();
            }
        }

        static String getAnswerKey(String examId) throws SQLException {
            String sql = "SELECT answers FROM answer_keys WHERE exam_id = ?";
            try (Connection con = getConn(); PreparedStatement ps = con.prepareStatement(sql)) {
                ps.setString(1, examId);
                ResultSet rs = ps.executeQuery();
                if (rs.next())
                    return rs.getString("answers");
            }
            return null;
        }

        static String listExams() throws SQLException {
            StringBuilder sb = new StringBuilder("[");
            String sql = "SELECT exam_id, subject, total_questions, created_at FROM answer_keys ORDER BY created_at DESC";
            try (Connection con = getConn();
                    PreparedStatement ps = con.prepareStatement(sql);
                    ResultSet rs = ps.executeQuery()) {
                boolean first = true;
                while (rs.next()) {
                    if (!first)
                        sb.append(",");
                    sb.append("{\"exam_id\":\"").append(escapeJson(rs.getString("exam_id"))).append("\"")
                            .append(",\"subject\":\"").append(escapeJson(rs.getString("subject"))).append("\"")
                            .append(",\"total_questions\":").append(rs.getInt("total_questions"))
                            .append(",\"created_at\":\"").append(rs.getString("created_at")).append("\"}");
                    ;
                    first = false;
                }
            }
            return sb.append("]").toString();
        }

        static void saveResult(String registerNo, String examId, String fullResult, String score) {
            try {
                String sql = "INSERT INTO omr_results (register_no, exam_id, full_result, score) VALUES (?,?,?,?)";
                try (Connection con = getConn(); PreparedStatement ps = con.prepareStatement(sql)) {
                    ps.setString(1, registerNo);
                    ps.setString(2, examId.isEmpty() ? null : examId);
                    ps.setString(3, fullResult);
                    ps.setInt(4, parseInt(score));
                    ps.executeUpdate();
                }
            } catch (Exception e) {
                System.err.println("[DB] saveResult error: " + e.getMessage());
            }
        }

        static String getResults(String registerNo, String examId) throws SQLException {
            StringBuilder sb = new StringBuilder("[");
            StringBuilder sql = new StringBuilder(
                    "SELECT id, register_no, exam_id, full_result, score, scanned_at " +
                            "FROM omr_results WHERE 1=1");
            List<String> params = new ArrayList<>();
            if (!registerNo.isEmpty()) {
                sql.append(" AND register_no = ?");
                params.add(registerNo);
            }
            if (!examId.isEmpty()) {
                sql.append(" AND exam_id = ?");
                params.add(examId);
            }
            sql.append(" ORDER BY scanned_at DESC LIMIT 200");

            try (Connection con = getConn(); PreparedStatement ps = con.prepareStatement(sql.toString())) {
                for (int i = 0; i < params.size(); i++)
                    ps.setString(i + 1, params.get(i));
                ResultSet rs = ps.executeQuery();
                boolean first = true;
                while (rs.next()) {
                    if (!first)
                        sb.append(",");
                    String fullResult = rs.getString("full_result");
                    if (fullResult == null)
                        fullResult = "{}";
                    sb.append("{\"id\":").append(rs.getInt("id"))
                            .append(",\"register_no\":\"").append(escapeJson(rs.getString("register_no"))).append("\"")
                            .append(",\"exam_id\":\"")
                            .append(escapeJson(rs.getString("exam_id") != null ? rs.getString("exam_id") : ""))
                            .append("\"")
                            .append(",\"score\":").append(rs.getInt("score"))
                            .append(",\"scanned_at\":\"").append(rs.getString("scanned_at")).append("\"")
                            .append(",\"detail\":").append(fullResult)
                            .append("}");
                    first = false;
                }
            }
            return sb.append("]").toString();
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // PYTHON RUNNER
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    static class PythonRunner {
        /** Calls the Python analyzer and returns the JSON string from stdout. */
        static String run(String imagePath, String answerKeyPath, String layoutPath) throws Exception {
            List<String> cmd = new ArrayList<>(Arrays.asList(
                    PYTHON_CMD, ANALYZER_PATH, imagePath));
            if (answerKeyPath != null) {
                cmd.add("--answer-key");
                cmd.add(answerKeyPath);
            }
            if (layoutPath != null && new File(layoutPath).exists()) {
                cmd.add("--layout");
                cmd.add(layoutPath);
            }

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(false);
            Process process = pb.start();

            // Read stdout (JSON result)
            StringBuilder out = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null)
                    out.append(line);
            }

            // Log stderr for debugging
            try (BufferedReader err = new BufferedReader(
                    new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = err.readLine()) != null)
                    System.err.println("[PY] " + line);
            }

            process.waitFor();
            return out.toString();
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // MULTIPART PARSER
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    static class MultipartParser {
        /**
         * Parses multipart/form-data.
         * Returns a map where:
         * text fields → String value
         * file fields → byte[] value (plus "<name>_filename" → String)
         */
        static Map<String, Object> parse(InputStream body, String contentType) throws IOException {
            Map<String, Object> result = new LinkedHashMap<>();
            if (contentType == null || !contentType.contains("boundary="))
                return result;

            String boundary = "--" + contentType.split("boundary=")[1].trim().replace("\"", "");
            byte[] bodyBytes = body.readAllBytes();

            // Split on the boundary marker
            byte[] boundaryBytes = boundary.getBytes(StandardCharsets.ISO_8859_1);
            List<byte[]> parts = splitBytes(bodyBytes, boundaryBytes);

            for (byte[] part : parts) {
                if (part.length < 4)
                    continue;
                // Find header / content separator (\r\n\r\n)
                int sep = indexOf(part, new byte[] { '\r', '\n', '\r', '\n' }, 0);
                if (sep < 0)
                    continue;

                String headers = new String(part, 0, sep, StandardCharsets.UTF_8);
                int contentStart = sep + 4;
                int contentEnd = part.length;
                // Strip trailing \r\n
                if (contentEnd >= 2 && part[contentEnd - 2] == '\r' && part[contentEnd - 1] == '\n')
                    contentEnd -= 2;

                byte[] content = Arrays.copyOfRange(part, contentStart, contentEnd);

                String name = extractDispositionParam(headers, "name");
                String filename = extractDispositionParam(headers, "filename");
                if (name == null)
                    continue;

                if (filename != null && !filename.isEmpty()) {
                    result.put(name, content);
                    result.put(name + "_filename", filename);
                } else {
                    result.put(name, new String(content, StandardCharsets.UTF_8).trim());
                }
            }
            return result;
        }

        private static String extractDispositionParam(String headers, String param) {
            Pattern p = Pattern.compile(param + "=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
            Matcher m = p.matcher(headers);
            return m.find() ? m.group(1) : null;
        }

        private static List<byte[]> splitBytes(byte[] source, byte[] delimiter) {
            List<byte[]> parts = new ArrayList<>();
            int start = 0;
            int idx;
            while ((idx = indexOf(source, delimiter, start)) != -1) {
                parts.add(Arrays.copyOfRange(source, start, idx));
                start = idx + delimiter.length;
                // Skip \r\n after boundary
                if (start < source.length - 1 && source[start] == '\r' && source[start + 1] == '\n')
                    start += 2;
            }
            if (start < source.length)
                parts.add(Arrays.copyOfRange(source, start, source.length));
            return parts;
        }

        private static int indexOf(byte[] src, byte[] target, int from) {
            outer: for (int i = from; i <= src.length - target.length; i++) {
                for (int j = 0; j < target.length; j++) {
                    if (src[i + j] != target[j])
                        continue outer;
                }
                return i;
            }
            return -1;
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // MINIMAL JSON UTILITY (no external lib)
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    static class JsonUtil {
        /** Parse top-level string key→value pairs from a JSON object string. */
        static Map<String, String> parseFlat(String json) {
            Map<String, String> map = new LinkedHashMap<>();
            Pattern p = Pattern.compile("\"([^\"]+)\"\\s*:\\s*\"([^\"]*)\"");
            Matcher m = p.matcher(json);
            while (m.find())
                map.put(m.group(1), m.group(2));
            // Also capture numbers
            Pattern pn = Pattern.compile("\"([^\"]+)\"\\s*:\\s*(-?\\d+)");
            Matcher mn = pn.matcher(json);
            while (mn.find())
                map.putIfAbsent(mn.group(1), mn.group(2));
            return map;
        }

        /** Extract a JSON object by key name from a JSON string. */
        static String extractObject(String json, String key) {
            Pattern p = Pattern.compile("\"" + key + "\"\\s*:\\s*(\\{[^}]*\\})");
            Matcher m = p.matcher(json);
            return m.find() ? m.group(1) : "";
        }

        /** Count the number of key-value pairs in a JSON object string. */
        static int countKeys(String json) {
            Pattern p = Pattern.compile("\"[^\"]+\"\\s*:");
            Matcher m = p.matcher(json);
            int count = 0;
            while (m.find())
                count++;
            return count;
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // CORS UTILITY
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    static class CORSUtil {
        static void addHeaders(HttpExchange ex) {
            ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
            ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
            ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type, Accept");
        }
    }

    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    // HELPERS
    // ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
    static void sendJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    static String strPart(Map<String, Object> parts, String key, String def) {
        Object v = parts.get(key);
        return (v instanceof String) ? (String) v : def;
    }

    static Map<String, String> parseQuery(String query) {
        Map<String, String> map = new LinkedHashMap<>();
        if (query == null || query.isEmpty())
            return map;
        for (String kv : query.split("&")) {
            String[] pair = kv.split("=", 2);
            if (pair.length == 2) {
                try {
                    map.put(URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                            URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
                } catch (Exception ignored) {
                }
            }
        }
        return map;
    }

    static String escapeJson(String s) {
        if (s == null)
            return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }
}
