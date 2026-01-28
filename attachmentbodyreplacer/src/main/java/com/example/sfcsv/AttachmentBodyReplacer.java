package com.example.sfcsv;

/**
 * Attachment.csv の Body を output.csv の「ファイルパス」で置換します（Idマッチ）。
 *
 * 使い方（対話形式）:
 * 1) Attachment.csv のパス、またはフォルダを入力（フォルダの場合CSVを選択）
 * 2) output.csv のパス、またはフォルダを入力（フォルダの場合CSVを選択）
 *
 * 出力:
 * - resultCsv : Attachment.csv と同じフォルダに <元ファイル名>_update.csv
 * 例) Attachment.csv -> Attachment_update.csv
 * - logFile : Attachment.csv と同じフォルダに replace_log.txt
 *
 * 仕様:
 * - 文字コードは UTF-8 固定
 * - output.csv は Id 列と Body(パス) 列を持つ想定（列名は固定）
 * - Attachment.csv の Body には Data Loader 用として「ローカルファイルのフルパス」を設定します
 * - BodyLength 列がある場合はファイルサイズで更新します（無い場合はスキップ）
 * - 出力CSVは全項目をダブルクォートで囲みます
 */
import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class AttachmentBodyReplacer {

    // ===== 列名定義（Attachment / output 共通で参照） =====
    // Attachment.csv / output.csv いずれも「Id」で突合する
    private static final String COL_ID = "Id";

    // Body 列：
    // - output.csv では「ローカルファイルのフルパス」
    // - Attachment.csv では「Data Loader 用の Body」
    private static final String COL_BODY = "Body";

    // Attachment.csv に BodyLength があれば、ファイルサイズで更新する
    private static final String COL_BODY_LENGTH = "BodyLength";

    // CSV の文字コードは UTF-8 固定
    private static final Charset CSV_CHARSET = StandardCharsets.UTF_8;

    // ========================
    // エントリポイント
    // ========================
    public static void main(String[] args) {
        // Windows PowerShell / CMD での日本語入力対策
        Charset consoleCs = getConsoleCharset();

        try (BufferedReader br = new BufferedReader(new InputStreamReader(System.in, consoleCs))) {

            // ---------- 1. Attachment.csv の指定 ----------
            // ファイル or フォルダ指定を許可
            Path attachmentCsv = promptCsvPath(br, "Attachment.csv のパス（またはフォルダ）を入力してください。");
            if (attachmentCsv == null)
                return;

            // ---------- 2. output.csv の指定 ----------
            // Base64CsvBatchConverter の出力を想定
            Path outputCsv = promptCsvPath(br, "output.csv のパス（またはフォルダ）を入力してください。");
            if (outputCsv == null)
                return;

            // ---------- 3. 出力先の決定 ----------
            // Attachment.csv と同じフォルダに *_update.csv と replace_log.txt を作成
            Path baseDir = attachmentCsv.getParent();
            if (baseDir == null)
                baseDir = Paths.get(".").toAbsolutePath();

            Path resultCsv = baseDir.resolve(buildUpdateFileName(attachmentCsv.getFileName().toString()));
            Path logFile = baseDir.resolve("replace_log.txt");

            // ---------- 4. 実行確認 ----------
            System.out.println("以下の内容で実行します。よろしければ y を入力してください。");
            System.out.println("Attachment CSV: " + attachmentCsv.toAbsolutePath());
            System.out.println("Output CSV    : " + outputCsv.toAbsolutePath());
            System.out.println("Result CSV    : " + resultCsv.toAbsolutePath());
            System.out.println("Log File      : " + logFile.toAbsolutePath());

            String confirm = br.readLine();
            if (confirm == null || !confirm.equalsIgnoreCase("y")) {
                System.out.println("中断しました。");
                return;
            }

            // ---------- 5. 本処理 ----------
            runReplace(attachmentCsv, outputCsv, resultCsv, logFile);

        } catch (Exception e) {
            System.err.println("[FATAL] " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }

    // ========================
    // メイン処理：Body 置換
    // ========================
    private static void runReplace(Path attachmentCsv, Path outputCsv, Path resultCsv, Path logFile)
            throws IOException {

        // ログは追記ではなく毎回新規作成
        try (PrintWriter log = new PrintWriter( // 置換結果の詳細・警告・サマリを書き出すログ出力
                new OutputStreamWriter(new FileOutputStream(logFile.toFile()), CSV_CHARSET), true)) {

            // ---------- 1. output.csv の読み込み ----------
            // Id -> ローカルファイルパス の Map を作成
            log.println("[INFO] Reading output.csv: " + outputCsv.toAbsolutePath());
            CsvTable outTable = CsvTable.read(outputCsv, CSV_CHARSET); // output.csv 全体（ヘッダ＋行データ）を保持

            int outIdIdx = outTable.indexOf(COL_ID); // output.csv の Id 列インデックス
            int outBodyIdx = outTable.indexOf(COL_BODY); // output.csv の Body（= ローカルパス）列インデックス

            if (outIdIdx < 0)
                throw new IllegalArgumentException("output.csv に Id 列がありません");
            if (outBodyIdx < 0)
                throw new IllegalArgumentException("output.csv に Body 列がありません");

            Map<String, String> idToPath = new HashMap<>(); // key: AttachmentId, value: 添付ファイルのローカルフルパス
            for (List<String> row : outTable.rows) { // output.csv の各行（1行=列値リスト）を走査
                String id = safeGet(row, outIdIdx).trim(); // 突合キー（AttachmentId）
                String path = safeGet(row, outBodyIdx).trim(); // 保存先ファイルのフルパス（Data Loader 用）
                if (!id.isEmpty() && !path.isEmpty()) {
                    idToPath.put(id, path);
                }
            }
            log.println("[INFO] output.csv mapping size = " + idToPath.size());

            // ---------- 2. Attachment.csv の読み込み ----------
            log.println("[INFO] Reading Attachment.csv: " + attachmentCsv.toAbsolutePath());
            CsvTable attTable = CsvTable.read(attachmentCsv, CSV_CHARSET); // Attachment.csv 全体（ヘッダ＋行データ）を保持

            int attIdIdx = attTable.indexOf(COL_ID); // Attachment.csv の Id 列インデックス
            int attBodyIdx = attTable.indexOf(COL_BODY); // Attachment.csv の Body 列インデックス（ここを書き換える）
            int attLenIdx = attTable.indexOf(COL_BODY_LENGTH); // Attachment.csv の BodyLength 列インデックス（あれば更新）

            if (attIdIdx < 0)
                throw new IllegalArgumentException("Attachment.csv に Id 列がありません");
            if (attBodyIdx < 0)
                throw new IllegalArgumentException("Attachment.csv に Body 列がありません");

            boolean hasBodyLength = attLenIdx >= 0; // BodyLength 列が存在するか（無ければサイズ更新しない）

            long replaced = 0; // 置換に成功した件数
            long skippedNoMap = 0; // output.csv に Id が見つからずスキップした件数
            long skippedNoFile = 0; // ローカルファイルが存在せずスキップした件数
            long errors = 0; // 置換処理中に例外が出た件数（行単位で継続）

            // ---------- 3. 行単位で Body を差し替え ----------
            for (List<String> row : attTable.rows) { // Attachment.csv の各行を走査して Body を差し替える
                String id = safeGet(row, attIdIdx).trim();
                if (id.isEmpty())
                    continue;

                // output.csv 側に対応する Id があるか
                String pathStr = idToPath.get(id);
                if (pathStr == null || pathStr.isEmpty()) { // output.csv から引いた「このIdに紐づくローカルパス」
                    skippedNoMap++;
                    continue;
                }

                Path filePath = Paths.get(pathStr); // 実在チェック／サイズ取得に使うファイルパス
                if (!Files.exists(filePath)) {
                    log.println("[WARN] File not found for Id=" + id + " path=" + pathStr);
                    skippedNoFile++;
                    continue;
                }

                try {
                    // Data Loader 用：Body にローカルファイルのフルパスを設定
                    row.set(attBodyIdx, filePath.toString());

                    // BodyLength 列が存在する場合のみ更新
                    if (hasBodyLength) {
                        long size = Files.size(filePath);
                        row.set(attLenIdx, String.valueOf(size));
                    }

                    replaced++;
                } catch (Exception e) {
                    errors++;
                    log.println("[ERROR] Failed to replace Id=" + id + " err=" + e.getMessage());
                }
            }

            // ---------- 4. 出力 ----------
            log.println("[INFO] Writing result: " + resultCsv.toAbsolutePath());
            attTable.write(resultCsv, CSV_CHARSET, true); // true = 全列クォート

            // ---------- 5. サマリ ----------
            log.println("[INFO] Done.");
            log.println("[INFO] replaced=" + replaced
                    + " skippedNoMap=" + skippedNoMap
                    + " skippedNoFile=" + skippedNoFile
                    + " errors=" + errors);
        }
    }

    // ========================
    // 入力補助（CSV指定）
    // ========================
    private static Path promptCsvPath(BufferedReader br, String prompt) throws IOException {
        while (true) {
            System.out.println(prompt);
            String input = normalizeUserPath(br.readLine());
            if (input.isEmpty())
                continue;

            Path p = Paths.get(input);

            // フォルダ指定なら CSV を選ばせる
            if (Files.isDirectory(p)) {
                return chooseCsvFromDirectory(br, p);
            }

            if (Files.exists(p) && Files.isRegularFile(p))
                return p;

            System.out.println("CSV が見つかりません: " + p);
        }
    }

    // フォルダ内 CSV 選択（1件なら自動）
    private static Path chooseCsvFromDirectory(BufferedReader br, Path dir) throws IOException {
        List<Path> csvs = new ArrayList<>(); // フォルダ内で見つかった *.csv の一覧
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.csv")) { // フォルダ内のCSVを列挙するストリーム
            for (Path p : ds)
                csvs.add(p);
        }
        csvs.sort(Comparator.comparing(a -> a.getFileName().toString()));

        if (csvs.isEmpty())
            return null;
        if (csvs.size() == 1)
            return csvs.get(0);

        for (int i = 0; i < csvs.size(); i++) { // i: 表示する候補の番号（0始まり）
            System.out.println("[" + (i + 1) + "] " + csvs.get(i).getFileName());
        }

        System.out.println("番号を入力してください:");
        int idx = Integer.parseInt(br.readLine()) - 1; // ユーザー入力の番号（1始まり）を 0始まりに変換
        return (idx >= 0 && idx < csvs.size()) ? csvs.get(idx) : null;
    }

    // ========================
    // ユーティリティ
    // ========================
    private static String buildUpdateFileName(String originalName) {
        int dot = originalName.lastIndexOf('.');
        if (dot > 0) {
            return originalName.substring(0, dot) + "_update" + originalName.substring(dot);
        }
        return originalName + "_update.csv";
    }

    private static String safeGet(List<String> row, int idx) {
        if (idx < 0 || idx >= row.size())
            return "";
        String v = row.get(idx);
        return v == null ? "" : v;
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

    private static Charset getConsoleCharset() {
        return System.getProperty("os.name").toLowerCase().contains("windows")
                ? Charset.forName("MS932")
                : StandardCharsets.UTF_8;
    }

    // ========================
    // CSV ヘルパ（最小実装）
    // ========================
    static class CsvTable {
        List<String> header;
        List<List<String>> rows;

        static CsvTable read(Path csv, Charset cs) throws IOException {
            CsvTable t = new CsvTable(); // 読み込んだCSV全体を格納する入れ物
            t.rows = new ArrayList<>(); // データ行（ヘッダ除く）を溜めるリスト

            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(csv.toFile()), cs))) {
                String h = br.readLine();
                if (h == null)
                    throw new IOException("CSV is empty");
                t.header = parseLine(h);

                String line; // 2行目以降の読み込み用
                while ((line = br.readLine()) != null) {
                    t.rows.add(parseLine(line));
                }
            }
            return t;
        }

        int indexOf(String name) {
            for (int i = 0; i < header.size(); i++) {
                String h = header.get(i);
                if (h != null && h.startsWith("\uFEFF"))
                    h = h.substring(1);
                if (name.equalsIgnoreCase(h))
                    return i;
            }
            return -1;
        }

        void write(Path out, Charset cs, boolean quoteAll) throws IOException {
            try (BufferedWriter bw = new BufferedWriter(
                    new OutputStreamWriter(new FileOutputStream(out.toFile()), cs))) {
                bw.write(join(header, quoteAll));
                bw.newLine();
                for (List<String> r : rows) {
                    bw.write(join(r, quoteAll));
                    bw.newLine();
                }
            }
        }

        static List<String> parseLine(String line) {
            List<String> out = new ArrayList<>(); // 解析した列値を順番に格納するリスト
            StringBuilder sb = new StringBuilder(); // 現在の列の文字を一時的に溜めるバッファ
            boolean inQuotes = false; // ダブルクォート内（"..."）を読んでいる最中か

            for (int i = 0; i < line.length(); i++) { // i: 文字位置（1文字ずつ走査）
                char c = line.charAt(i); // 現在処理中の1文字
                if (i == 0 && c == '\uFEFF')
                    continue; // BOM 対策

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

        static String join(List<String> cols, boolean quoteAll) {
            StringBuilder sb = new StringBuilder(); // 1行分のCSV文字列を組み立てるバッファ
            for (int i = 0; i < cols.size(); i++) { // i: 列番号（0始まり）
                if (i > 0)
                    sb.append(',');
                String v = cols.get(i) == null ? "" : cols.get(i); // この列の値（nullは空文字に寄せる）
                if (quoteAll || v.contains(",") || v.contains("\"")) {
                    sb.append('"').append(v.replace("\"", "\"\"")).append('"');
                } else {
                    sb.append(v);
                }
            }
            return sb.toString();
        }
    }
}
