package com.example.sfcsv;

/**
 * Base64CsvBatchConverter（対話入力版）
 *
 * 【目的】
 *  - Salesforce の Attachment エクスポートCSV（Body が Base64）から、添付実体ファイルをローカルに抽出する。
 *  - Data Loader で Attachment を Insert/Update できる形のCSV（output.csv）を生成する。
 *
 * 【入力】
 *  - 入力CSV：ファイル指定 or フォルダ指定
 *      フォルダ指定時は、フォルダ内の *.csv を列挙し、
 *      1件なら自動選択／複数なら番号選択で対象CSVを決める。
 *  - 出力CSV：ファイル指定 or フォルダ指定（フォルダなら output.csv を自動補完）
 *  - 抽出先フォルダ：デコードしたファイルの保存先
 *
 * 【出力】
 *  - 出力CSV（UTF-8）：Id, ParentId, Name, Body の4列固定
 *      Name：Salesforce上に登録されるファイル名（表示名）
 *      Body：ローカルに保存したファイルのフルパス（Data Loader がこのファイルを読み込む）
 *  - 抽出ファイル：<抽出先> に「AttachmentId_元ファイル名」で保存
 *      → 同じ Name が複数あっても上書きされない（Id は一意のため）
 *
 * 【注意】
 *  - 入力CSV/出力CSV は UTF-8 固定（BOM ありは parseLine で吸収）。
 *  - コンソール入力は Windows では MS932（日本語入力の文字化け対策）。
 */
import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.Base64;

public class Base64CsvBatchConverter {

    public static void main(String[] args) {

        if (args != null && args.length >= 3) {
            run(
                    normalizeUserPath(args[0]),
                    normalizeUserPath(args[1]),
                    normalizeUserPath(args[2]));
            return;
        }

        Charset consoleCs = getConsoleCharset();

        try (BufferedReader br = new BufferedReader(new InputStreamReader(System.in, consoleCs))) {

            System.out.println("入力CSVのパス（またはフォルダ）を入力してください。");
            Path inputPath = Paths.get(normalizeUserPath(readNonEmptyLine(br)));

            if (Files.isDirectory(inputPath)) {
                Path selected = chooseCsvFromDirectory(br, inputPath);
                if (selected == null)
                    return;
                inputPath = selected;
            }

            if (!Files.exists(inputPath) || !Files.isRegularFile(inputPath)) {
                System.out.println("入力CSVが存在しません: " + inputPath);
                return;
            }

            Path outputCsvPath = promptOutputCsvPath(br);
            Path outputDirPath = promptOutputDir(br);

            System.out.println("以下の内容で実行します。よろしければ y を入力してください。");
            System.out.println("入力CSV: " + inputPath);
            System.out.println("出力CSV: " + outputCsvPath);
            System.out.println("抽出先フォルダ: " + outputDirPath);

            if (!"y".equalsIgnoreCase(br.readLine())) {
                System.out.println("中断しました。");
                return;
            }

            run(inputPath.toString(), outputCsvPath.toString(), outputDirPath.toString());

        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    // ======================
    // メイン処理
    // ======================
    private static void run(String inputCsvPath, String outputCsvPath, String outputDir) {

        try {
            Files.createDirectories(Paths.get(outputDir));
        } catch (IOException e) {
            System.err.println("抽出先フォルダ作成失敗: " + e.getMessage());
            return;
        }

        try (
                BufferedReader br = new BufferedReader(
                        new InputStreamReader(new FileInputStream(inputCsvPath), StandardCharsets.UTF_8));
                BufferedWriter bw = new BufferedWriter(
                        new OutputStreamWriter(new FileOutputStream(outputCsvPath), StandardCharsets.UTF_8))) {
            String headerLine = br.readLine();
            if (headerLine == null) {
                System.err.println("CSVが空です");
                return;
            }

            List<String> header = parseLine(headerLine);

            int idIdx = findHeaderIndex(header, "Id");
            int parentIdIdx = findHeaderIndex(header, "ParentId");
            int nameIdx = findHeaderIndex(header, "Name");
            int bodyIdx = findHeaderIndex(header, "Body");

            if (idIdx < 0 || parentIdIdx < 0 || nameIdx < 0 || bodyIdx < 0) {
                System.err.println("必要な列(Id, ParentId, Name, Body)が見つかりません");
                return;
            }

            bw.write(csvJoin(Arrays.asList("Id", "ParentId", "Name", "Body")));
            bw.newLine();

            String line;
            int count = 0;

            while ((line = br.readLine()) != null) {
                List<String> cols = parseLine(line);

                if (cols.size() <= Math.max(Math.max(idIdx, parentIdIdx), Math.max(nameIdx, bodyIdx))) {
                    continue;
                }

                String id = cols.get(idIdx).trim();
                String parentId = cols.get(parentIdIdx).trim();
                String name = cols.get(nameIdx).trim();
                String body = cols.get(bodyIdx).trim();

                if (id.isEmpty() || name.isEmpty() || body.isEmpty()) {
                    continue;
                }

                // ===== ここが今回の修正ポイント =====
                // 保存ファイル名：AttachmentId_元ファイル名
                String safeOriginalName = sanitizeFileName(name);
                String savedFileName = id + "_" + safeOriginalName;
                String savedFilePath = Paths.get(outputDir, savedFileName).toString();
                // ==================================

                try {
                    byte[] bytes = Base64.getDecoder().decode(body);
                    Files.write(Paths.get(savedFilePath), bytes);

                    // CSVのNameは「元の名前」のまま
                    bw.write(csvJoin(Arrays.asList(
                            id,
                            parentId,
                            safeOriginalName,
                            savedFilePath)));
                    bw.newLine();

                    count++;
                    if (count % 1000 == 0) {
                        System.out.println(count + " 件処理中...");
                    }

                } catch (Exception e) {
                    System.err.println("失敗: Id=" + id + " Name=" + name);
                }
            }

            System.out.println("処理完了 件数: " + count);

        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    // ======================
    // 補助メソッド群
    // ======================
    private static Path promptOutputCsvPath(BufferedReader br) throws IOException {
        while (true) {
            System.out.println("出力CSVのパスを入力してください（フォルダ指定可）。");
            String s = normalizeUserPath(br.readLine());
            if (s.isEmpty())
                continue;

            Path p = Paths.get(s);
            if (Files.exists(p) && Files.isDirectory(p)) {
                return p.resolve("output.csv");
            }
            if (s.endsWith("\\") || s.endsWith("/")) {
                return p.resolve("output.csv");
            }
            if (!hasExtension(p.getFileName().toString())) {
                p = p.resolveSibling(p.getFileName().toString() + ".csv");
            }
            Files.createDirectories(p.getParent());
            return p;
        }
    }

    private static Path promptOutputDir(BufferedReader br) throws IOException {
        while (true) {
            System.out.println("抽出ファイル保存先フォルダのパスを入力してください。");
            String s = normalizeUserPath(br.readLine());
            if (s.isEmpty())
                continue;

            Path p = Paths.get(s);
            Files.createDirectories(p);
            if (Files.isDirectory(p))
                return p;
        }
    }

    private static Path chooseCsvFromDirectory(BufferedReader br, Path dir) throws IOException {
        List<Path> csvs = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.csv")) {
            for (Path p : ds)
                csvs.add(p);
        }

        if (csvs.isEmpty())
            return null;
        if (csvs.size() == 1)
            return csvs.get(0);

        for (int i = 0; i < csvs.size(); i++) {
            System.out.println("[" + (i + 1) + "] " + csvs.get(i).getFileName());
        }

        System.out.println("番号を入力してください:");
        int idx = Integer.parseInt(br.readLine()) - 1;
        return (idx >= 0 && idx < csvs.size()) ? csvs.get(idx) : null;
    }

    private static int findHeaderIndex(List<String> header, String name) {
        for (int i = 0; i < header.size(); i++) {
            String h = header.get(i).trim();
            if (!h.isEmpty() && h.charAt(0) == '\uFEFF')
                h = h.substring(1);
            if (h.equalsIgnoreCase(name))
                return i;
        }
        return -1;
    }

    private static List<String> parseLine(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean inQuotes = false;

        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (i == 0 && c == '\uFEFF')
                continue;

            if (c == '"') {
                if (inQuotes && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    sb.append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
            } else if (c == ',' && !inQuotes) {
                out.add(sb.toString());
                sb.setLength(0);
            } else {
                sb.append(c);
            }
        }
        out.add(sb.toString());
        return out;
    }

    private static String csvJoin(List<String> cols) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cols.size(); i++) {
            if (i > 0)
                sb.append(',');
            String v = cols.get(i);
            if (v.contains(",") || v.contains("\"")) {
                sb.append('"').append(v.replace("\"", "\"\"")).append('"');
            } else {
                sb.append(v);
            }
        }
        return sb.toString();
    }

    private static boolean hasExtension(String name) {
        int i = name.lastIndexOf('.');
        return i > 0 && i < name.length() - 1;
    }

    private static String sanitizeFileName(String name) {
        return name.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private static String normalizeUserPath(String s) {
        if (s == null)
            return "";
        s = s.trim().replace("\u3000", "");
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static String readNonEmptyLine(BufferedReader br) throws IOException {
        while (true) {
            String s = normalizeUserPath(br.readLine());
            if (!s.isEmpty())
                return s;
        }
    }

    private static Charset getConsoleCharset() {
        return System.getProperty("os.name").toLowerCase().contains("windows")
                ? Charset.forName("MS932")
                : StandardCharsets.UTF_8;
    }
}
