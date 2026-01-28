package com.example.sfcsv;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * EventTaskIdReplacer
 *
 * 旧Id（Legacy_Id__c）を新Id（Id）でWhatId/WhoIdを置換する
 *
 * 出力ファイルは全項目ダブルクォーテーションで囲む
 *
 * Event.csvだけの場合、Event_updated.csvを出力
 * Task.csvだけの場合、Task_updated.csvを出力
 * 両方ある場合、両方のファイルを出力
 */
public class EventTaskIdReplacer {
    private static final Logger LOG = Logger.getLogger(EventTaskIdReplacer.class.getName());

    // 行動（Event）オブジェクトとToDo（Task）オブジェクトのCSVファイル名
    private static final String DEFAULT_EVENT_FILE = "Event.csv";
    private static final String DEFAULT_TASK_FILE = "Task.csv";

    // 置換後の行動（Event）オブジェクトとToDo（Task）オブジェクトのCSVファイル名
    private static final String DEFAULT_EVENT_OUTPUT = "Event_updated.csv";
    private static final String DEFAULT_TASK_OUTPUT = "Task_updated.csv";

    // WhatIdの参照ファイル
    private static final Map<String, String> WHAT_PREFIX_TO_FILE = Map.ofEntries(
            Map.entry("0Q0", "Quote.csv"),
            Map.entry("01t", "Product2.csv"),
            Map.entry("006", "Opportunity.csv"),
            Map.entry("701", "Campaign.csv"),
            Map.entry("800", "Contract.csv"),
            Map.entry("500", "Case.csv"),
            Map.entry("001", "Account.csv"));

    // WhoIdの参照ファイル
    private static final Map<String, String> WHO_PREFIX_TO_FILE = Map.ofEntries(
            Map.entry("00Q", "Lead.csv"),
            Map.entry("003", "Contact.csv"));

    public static void main(String[] args) {
        try {
            // -h/--helpの場合、ヘルプを表示して処理を終了
            Options opt = Options.parse(args);
            if (opt.showHelp) {
                printHelp();
                return;
            }

            // 作業ディレクトリの設定
            Path dir = opt.dir != null ? opt.dir : Paths.get("").toAbsolutePath();
            // エンコードの指定がなければUTF-8とする
            Charset charset = Charset.forName(opt.encoding != null ? opt.encoding : "UTF-8");

            // 参照ファイルを読み込んでLegacy_Id__cとIdをマッピングする
            Map<String, Map<String, String>> fileToLegacyMap = new HashMap<>();
            // WhatId対象のCSVファイルのマッピング
            for (String fileName : WHAT_PREFIX_TO_FILE.values()) {
                Path p = dir.resolve(fileName);
                fileToLegacyMap.put(fileName, loadLegacyIdMap(p, charset));
            }
            // WhoId対象のCSVファイルのマッピング
            for (String fileName : WHO_PREFIX_TO_FILE.values()) {
                Path p = dir.resolve(fileName);
                fileToLegacyMap.put(fileName, loadLegacyIdMap(p, charset));
            }

            // Determine which input files to process
            List<Target> targets = new ArrayList<>();
            // Event.csvとTask.csvが存在するかチェック
            boolean anyExplicit = (opt.eventFile != null) || (opt.taskFile != null);

            if (!anyExplicit) {
                // Event.csv、Task.csvが存在しない場合、エラーとする
                Path eventPath = dir.resolve(DEFAULT_EVENT_FILE);
                Path taskPath = dir.resolve(DEFAULT_TASK_FILE);

                if (Files.exists(eventPath)) {
                    targets.add(new Target("Event", eventPath, dir.resolve(DEFAULT_EVENT_OUTPUT)));
                }
                if (Files.exists(taskPath)) {
                    targets.add(new Target("Task", taskPath, dir.resolve(DEFAULT_TASK_OUTPUT)));
                }

                if (targets.isEmpty()) {
                    throw new IllegalArgumentException(
                            "No input files found. Place Event.csv and/or Task.csv in: " + dir);
                }
            } else {
                if (opt.eventFile != null) {
                    // Event.csvが存在する場合、Event.csvを処理対象に加える
                    Path in = dir.resolve(opt.eventFile);
                    Path out = dir.resolve(opt.eventOutFile != null ? opt.eventOutFile : DEFAULT_EVENT_OUTPUT);
                    targets.add(new Target("Event", in, out));
                }
                if (opt.taskFile != null) {
                    // Task.csvが存在する場合、Task.csvを処理対象に加える
                    Path in = dir.resolve(opt.taskFile);
                    Path out = dir.resolve(opt.taskOutFile != null ? opt.taskOutFile : DEFAULT_TASK_OUTPUT);
                    targets.add(new Target("Task", in, out));
                }
            }

            // 入出力チェック
            for (Target t : targets) {
                // 入力ファイルがない場合エラーとする
                if (!Files.exists(t.inPath)) {
                    throw new IllegalArgumentException(t.kind + " file not found: " + t.inPath);
                }
                // すでに出力ファイルが存在する状態でoverwriteを指定しないで実行した場合エラーとする
                if (Files.exists(t.outPath) && !opt.overwrite) {
                    throw new IllegalArgumentException(
                            "Output file already exists: " + t.outPath + " (use --overwrite to replace)");
                }
            }

            // 問題がない場合CSVファイルの作成を行う
            for (Target t : targets) {
                processActivityCsv(t.kind, t.inPath, t.outPath, charset, fileToLegacyMap);
                LOG.info("Done. Output (" + t.kind + "): " + t.outPath.toAbsolutePath());
            }

        } catch (Exception e) {
            LOG.log(Level.SEVERE, e.getMessage(), e);
            System.err.println();
            System.err.println("ERROR: " + e.getMessage());
            System.err.println("Use -h for help.");
            System.exit(1);
        }
    }

    // ヘルプの内容
    private static void printHelp() {
        System.out.println("Event.csvとTask.csvのWatId/WhoIdを旧Id（Legacy_Id__c）から新Id（Id）に置き換える");
        System.out.println();
        System.out.println("Usage:");
        System.out.println(
                "  java -jar sf-event_task-csv-id-updater.jar [--dir <folder>] [--encoding <name>] [--overwrite]");
        System.out.println(
                "  java -jar sf-event_task-csv-id-updater.jar [--dir <folder>] --event <Event.csv> [--eventOut <output.csv>] [--encoding <name>] [--overwrite]");
        System.out.println(
                "  java -jar sf-event_task-csv-id-updater.jar [--dir <folder>] --task  <Task.csv>  [--taskOut  <output.csv>] [--encoding <name>] [--overwrite]");
        System.out.println(
                "  java -jar sf-event_task-csv-id-updater.jar [--dir <folder>] --event <Event.csv> --task <Task.csv> [--eventOut ...] [--taskOut ...] [--encoding <name>] [--overwrite]");
        System.out.println();
        System.out.println("Default behavior (no args):");
        System.out.println("  - If Event.csv exists -> writes Event_updated.csv");
        System.out.println("  - If Task.csv exists  -> writes Task_updated.csv");
        System.out.println("  - If both exist       -> writes both");
        System.out.println();
        System.out.println("Required mapping files (in the same folder):");
        System.out.println(
                "  Account.csv, Campaign.csv, Case.csv, Contact.csv, Contract.csv, Lead.csv, Opportunity.csv, Product2.csv, Quote.csv");
        System.out.println();
        System.out.println("Mapping rule (WhatId prefix -> file):");
        for (var e : WHAT_PREFIX_TO_FILE.entrySet()) {
            System.out.println("  " + e.getKey() + " -> " + e.getValue());
        }
        System.out.println("Mapping rule (WhoId prefix -> file):");
        for (var e : WHO_PREFIX_TO_FILE.entrySet()) {
            System.out.println("  " + e.getKey() + " -> " + e.getValue());
        }
        System.out.println();
        System.out.println("The mapping CSVs must have columns: \"Id\" and \"Legacy_Id__c\" (case-insensitive).");
        System.out.println("Event.csv/Task.csv must have columns: \"WhatId\" and \"WhoId\" (case-insensitive).");
        System.out.println();
        System.out.println("Backward compatible option:");
    }

    // 参照ファイルのマッピング
    private static Map<String, String> loadLegacyIdMap(Path csvPath, Charset charset) throws IOException {
        // 参照ファイルが存在しない場合、エラーとする
        if (!Files.exists(csvPath)) {
            throw new IllegalArgumentException("Mapping file not found: " + csvPath);
        }

        try (BufferedReader br = Files.newBufferedReader(csvPath, charset)) {
            String headerLine = br.readLine();
            // 1行目が空行の場合、エラーとする
            if (headerLine == null) {
                throw new IllegalArgumentException("Empty mapping file: " + csvPath);
            }

            // IdとLegacy_Id__cを取得
            List<String> headers = Csv.parseLine(headerLine);
            int idIdx = findColumnIndex(headers, "Id");
            int legacyIdx = findColumnIndex(headers, "Legacy_Id__c");
            // IdまたはLegacy_Id__cが空の場合、エラーとする
            if (idIdx < 0 || legacyIdx < 0) {
                throw new IllegalArgumentException("Mapping file must have columns Id and Legacy_Id__c: " + csvPath);
            }

            // 問題がなければIdとLegacy_Id__cをmapに格納して返却する
            Map<String, String> map = new HashMap<>();
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isEmpty())
                    continue;
                List<String> cols = Csv.parseLine(line);
                String id = getSafe(cols, idIdx);
                String legacy = getSafe(cols, legacyIdx);
                if (legacy == null || legacy.isBlank())
                    continue;
                if (id == null || id.isBlank())
                    continue;

                map.put(legacy.trim(), id.trim());
            }
            LOG.info("Loaded " + map.size() + " mappings from " + csvPath.getFileName());
            return map;
        }
    }

    // Event.csvとTask.csvの更新後ファイルを作成する
    private static void processActivityCsv(String kind,
            Path inPath,
            Path outPath,
            Charset charset,
            Map<String, Map<String, String>> fileToLegacyMap) throws IOException {

        try (BufferedReader br = Files.newBufferedReader(inPath, charset);
                BufferedWriter bw = Files.newBufferedWriter(outPath, charset,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {

            // ヘッダ行が空だった場合、エラーとする
            String headerLine = br.readLine();
            if (headerLine == null) {
                throw new IllegalArgumentException("Empty " + kind + " file: " + inPath);
            }

            // ヘッダ行にWhatId/WhoIdの列がなかった場合、エラーとする
            List<String> headers = Csv.parseLine(headerLine);
            int whatIdx = findColumnIndex(headers, "WhatId");
            int whoIdx = findColumnIndex(headers, "WhoId");
            if (whatIdx < 0 || whoIdx < 0) {
                throw new IllegalArgumentException(kind + ".csv must have columns WhatId and WhoId: " + inPath);
            }

            // ヘッダ行にダブルクォーテーションをつけて出力する
            bw.write(Csv.toLine(headers));
            bw.newLine();

            String line;
            long processed = 0; // 処理数
            long whatReplaced = 0; // whatId置換数
            long whoReplaced = 0; // whoId置換数

            // Task.csv/Event.csvの行数分処理を繰り返す
            while ((line = br.readLine()) != null) {
                if (line.isEmpty())
                    continue;

                List<String> cols = Csv.parseLine(line);

                // 列数が足りない場合、空文字で保管する（ヘッダ列数に合わせる）
                while (cols.size() < headers.size())
                    cols.add("");

                // WhatIdの置換を行い、whatId置換数のカウントを行う
                String oldWhat = getSafe(cols, whatIdx);
                String newWhat = replaceByPrefix(oldWhat, WHAT_PREFIX_TO_FILE, fileToLegacyMap);
                if (!Objects.equals(oldWhat, newWhat)) {
                    cols.set(whatIdx, newWhat);
                    whatReplaced++;
                }

                // WhoIdの置換を行い、WhoId置換数のカウントを行う
                String oldWho = getSafe(cols, whoIdx);
                String newWho = replaceByPrefix(oldWho, WHO_PREFIX_TO_FILE, fileToLegacyMap);
                if (!Objects.equals(oldWho, newWho)) {
                    cols.set(whoIdx, newWho);
                    whoReplaced++;
                }

                // ダブルクォーテーションをつけて出力し、処理数のカウントを行う
                bw.write(Csv.toLine(cols));
                bw.newLine();
                processed++;
            }

            // 処理結果のログ出力
            LOG.info("Processed " + kind + " rows: " + processed);
            LOG.info("Replaced WhatId  : " + whatReplaced);
            LOG.info("Replaced WhoId   : " + whoReplaced);
        }
    }

    // 参照ファイルをもとにWhatId/WhoIdの置換を行う
    private static String replaceByPrefix(String oldId,
            Map<String, String> prefixToFile,
            Map<String, Map<String, String>> fileToLegacyMap) {
        // 旧Id(Legacy_Id__c)がnull、空文字、3文字未満の場合、空文字またはそのままIdを返却する
        if (oldId == null)
            return "";
        String v = oldId.trim();
        if (v.isEmpty())
            return v;
        if (v.length() < 3)
            return v;

        // Idの頭3文字をもとに参照先CSVを判定し、対応するCSVファイルがない場合、そのままIdを返却する
        String prefix = v.substring(0, 3);
        String fileName = prefixToFile.get(prefix);
        if (fileName == null)
            return v;

        // 旧Idが見つかったら新Idを返却する
        // 旧Idがない場合、そのままIdを返却する
        Map<String, String> legacyMap = fileToLegacyMap.get(fileName);
        if (legacyMap == null)
            return v;

        String mapped = legacyMap.get(v);
        return mapped != null ? mapped : v;
    }

    // Legacy_Id__c、Id、WhatId、WhoIdの列を探す（大文字、小文字は無視される）
    private static int findColumnIndex(List<String> headers, String target) {
        for (int i = 0; i < headers.size(); i++) {
            String h = headers.get(i);
            if (h == null)
                continue;
            if (h.trim().equalsIgnoreCase(target))
                return i;
        }
        return -1;
    }

    // Legacy_Id__c、Id、WhatId、WhoIdを探し、返却する（範囲外、NULLの場合、空文字を返却する）
    private static String getSafe(List<String> cols, int idx) {
        if (idx < 0 || idx >= cols.size())
            return "";
        String v = cols.get(idx);
        return v == null ? "" : v;
    }

    // Event/Taskごとの入出力パスを設定
    private static class Target {
        final String kind; // Event/Taskファイル
        final Path inPath; // 入力先
        final Path outPath; // 出力先

        Target(String kind, Path inPath, Path outPath) {
            this.kind = kind;
            this.inPath = inPath;
            this.outPath = outPath;
        }
    }

    // オプションの設定
    private static class Options {
        Path dir; // ディレクトリ
        String eventFile; // Event入力ファイル
        String eventOutFile; // Event出力ファイル
        String taskFile; // Task入力ファイル
        String taskOutFile; // Task出力ファイル
        String encoding; // エンコーディング
        boolean overwrite; // 上書き設定
        boolean showHelp; // ヘルプ設定

        static Options parse(String[] args) {
            Options opt = new Options();
            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                switch (a) {
                    // ヘルプの設定
                    case "-h":
                    case "--help":
                        opt.showHelp = true;
                        break;
                    // 上書きの設定
                    case "--overwrite":
                        opt.overwrite = true;
                        break;
                    // 作業ディレクトリの設定
                    case "--dir":
                        if (i + 1 >= args.length)
                            throw new IllegalArgumentException("--dir requires a value");
                        opt.dir = Paths.get(args[++i]).toAbsolutePath();
                        break;
                    // エンコーディングの設定
                    case "--encoding":
                        if (i + 1 >= args.length)
                            throw new IllegalArgumentException("--encoding requires a value");
                        opt.encoding = args[++i];
                        break;
                    // Event入力ファイル名の設定
                    case "--event":
                        if (i + 1 >= args.length)
                            throw new IllegalArgumentException("--event requires a value");
                        opt.eventFile = args[++i];
                        break;
                    // Event出力ファイル名の設定
                    case "--eventOut":
                        if (i + 1 >= args.length)
                            throw new IllegalArgumentException("--eventOut requires a value");
                        opt.eventOutFile = args[++i];
                        break;
                    // Task入力ファイル名の設定
                    case "--task":
                        if (i + 1 >= args.length)
                            throw new IllegalArgumentException("--task requires a value");
                        opt.taskFile = args[++i];
                        break;
                    // Task出力ファイル名の設定
                    case "--taskOut":
                        if (i + 1 >= args.length)
                            throw new IllegalArgumentException("--taskOut requires a value");
                        opt.taskOutFile = args[++i];
                        break;

                    default:
                        throw new IllegalArgumentException("Unknown option: " + a);
                }
            }
            return opt;
        }
    }

    /**
     * Minimal CSV parser/writer:
     * - Supports commas inside quotes
     * - Supports escaped quotes ("")
     * - Tolerates missing closing quote at end of line (broken exports)
     * Writer always outputs all fields quoted.
     */
    private static class Csv {
        static List<String> parseLine(String line) {
            ArrayList<String> out = new ArrayList<>();
            // れ刑された行レコードがNullの場合、空行を返却する
            if (line == null)
                return out;

            StringBuilder sb = new StringBuilder();
            boolean inQuotes = false; // true：ダブルクォーテーションの中/false：ダブルクォーテーションの外

            // 行内の文字列数分処理を繰り返す
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);

                // 現在の文字列の判定
                if (c == '"') {
                    // ダブルクォーテーションの場合
                    if (inQuotes) {
                        // ダブルクォーテーションの中の場合
                        if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                            // 次の文字が存在 かつ 次の文字もダブルクォーテーションの場合、ダブルクォーテーションを付与
                            sb.append('"');
                            i++;
                        } else {
                            // 次の文字列がダブルクォーテーションでない場合、フラグを外に設定
                            inQuotes = false;
                        }
                    } else {
                        // ダブルクォーテーションの外の場合、フラグを中に設定
                        inQuotes = true;
                    }
                } else if (c == ',' && !inQuotes) {
                    // カンマ かつ ダブルクォーテーションの外の場合、リストに追加
                    out.add(sb.toString());
                    sb.setLength(0);
                } else {
                    // 文字列に追加
                    sb.append(c);
                }
            }
            // 最終列をリストに追加
            out.add(sb.toString());

            // CSVの値の先頭についているBOMを取り除く
            for (int i = 0; i < out.size(); i++) {
                String v = out.get(i);
                if (v != null && !v.isEmpty() && v.charAt(0) == '\uFEFF') {
                    out.set(i, v.substring(1));
                }
            }
            return out;
        }

        // 項目ごとにダブルクォーテーションを付与する
        static String toLine(List<String> fields) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < fields.size(); i++) {
                if (i > 0)
                    sb.append(',');
                String v = fields.get(i);
                if (v == null)
                    v = "";
                sb.append('"');
                // escape quotes by doubling
                for (int k = 0; k < v.length(); k++) {
                    char c = v.charAt(k);
                    if (c == '"')
                        sb.append("\"\"");
                    else
                        sb.append(c);
                }
                sb.append('"');
            }
            return sb.toString();
        }
    }
}
