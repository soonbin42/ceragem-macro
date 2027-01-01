package com.jinanhealing.ceragemmacro;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 실패 기록 모음. 실패·확인 안 됨·앱 재실행·네트워크 알림이 있었던 실행만 앱 안에 계속 쌓는다.
 * 파일이 너무 커지면 오래된 것부터 지운다.
 */
public final class FailHistory {
    private static final String FILE = "fail_history.txt";
    private static final int MAX_BYTES = 300_000;
    private static final String SEP = "\n════════════════════════════════\n";

    private FailHistory() {
    }

    private static File file(Context ctx) {
        return new File(ctx.getFilesDir(), FILE);
    }

    private static String limitBlock(String block) {
        if (block.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES) return block;
        // 가장 최근 실행 하나가 한도를 넘더라도 결과 요약은 보존한다.
        String suffix = "\n…(상세 기록 일부 생략)";
        byte[] bytes = block.getBytes(StandardCharsets.UTF_8);
        int end = MAX_BYTES - suffix.getBytes(StandardCharsets.UTF_8).length;
        while ((bytes[end] & 0xc0) == 0x80) end--;
        return new String(bytes, 0, end, StandardCharsets.UTF_8) + suffix;
    }

    public static synchronized void append(Context ctx, String block) {
        try {
            block = limitBlock(block);
            String old = read(ctx);
            String all = old.isEmpty() ? block : old + SEP + block;
            byte[] data = all.getBytes(StandardCharsets.UTF_8);
            if (data.length > MAX_BYTES) {
                // 오래된 실행부터 잘라낸다
                String[] parts = all.split(Pattern.quote(SEP));
                StringBuilder sb = new StringBuilder();
                for (int i = parts.length - 1; i >= 0; i--) {
                    String add = sb.length() == 0 ? parts[i] : parts[i] + SEP + sb;
                    if (add.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) break;
                    sb.setLength(0);
                    sb.append(add);
                }
                all = sb.toString();
                data = all.getBytes(StandardCharsets.UTF_8);
            }
            try (FileOutputStream fos = new FileOutputStream(file(ctx), false)) {
                fos.write(data);
            }
        } catch (Exception ignored) {
        }
    }

    public static synchronized String read(Context ctx) {
        File f = file(ctx);
        if (!f.exists()) return "";
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            while (off < buf.length) {
                int r = in.read(buf, off, buf.length - off);
                if (r < 0) break;
                off += r;
            }
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    public static synchronized void clear(Context ctx) {
        //noinspection ResultOfMethodCallIgnored
        file(ctx).delete();
    }

    /** 저장된 실행(묶음) 수. */
    public static int count(Context ctx) {
        String s = read(ctx);
        if (s.isEmpty()) return 0;
        return s.split(Pattern.quote(SEP)).length;
    }

    /** 공유용: 맨 위에 기기별·원인별 집계를 붙인다. */
    public static String withSummary(Context ctx) {
        String s = read(ctx);
        if (s.isEmpty()) return "";
        StringBuilder result = new StringBuilder("# 세라젬 일괄조작 문제 기록 (저장된 실행만)\n");
        Map<String,StringBuilder> versions = new LinkedHashMap<>();
        for (String block : s.split(Pattern.quote(SEP))) {
            int end = block.indexOf('\n');
            String header = end < 0 ? block : block.substring(0,end);
            int pos = header.lastIndexOf(" · v");
            String version = pos < 0 ? "버전 미상" : header.substring(pos+3);
            versions.computeIfAbsent(version, k -> new StringBuilder()).append(block).append('\n');
        }
        for (Map.Entry<String,StringBuilder> part : versions.entrySet())
            result.append("\n# ").append(part.getKey()).append("\n").append(summarize(part.getValue().toString()));
        return result.append("\n## 실행별 기록\n\n").append(s).toString();
    }

    static String summarize(String s) {
        int stops = 0;
        Map<String, Integer> perDevice = new TreeMap<>();
        Map<String, Integer> perReason = new LinkedHashMap<>();
        Pattern p = Pattern.compile("^(❌|⚠️?|❔) (.+? \\d+) — (.*)$", Pattern.MULTILINE);
        Matcher m = p.matcher(s);
        while (m.find()) {
            if (m.group(3).contains("중지됨")) { stops++; continue; }
            perDevice.merge(m.group(2), 1, Integer::sum);
            String reason = m.group(3).trim();
            int detail = reason.indexOf(" (");
            if (detail > 0 && reason.substring(0, detail).contains("온도")) {
                reason = reason.substring(0, detail);
            } else if (reason.contains("작동 시작 / ")) {
                reason = reason.substring(reason.indexOf("작동 시작 / ") + "작동 시작 / ".length());
            }
            if (reason.length() > 40) reason = reason.substring(0, 40) + "…";
            perReason.merge(reason, 1, Integer::sum);
        }
        int net = 0;
        Matcher nm = Pattern.compile("네트워크 알림 (\\d+)번").matcher(s);
        while (nm.find()) net += Integer.parseInt(nm.group(1));

        StringBuilder sb = new StringBuilder();
        sb.append("사용자 중지 기기 ").append(stops).append("건 (문제 집계 제외)\n");
        sb.append("## 기기별 문제 횟수\n");
        if (perDevice.isEmpty()) sb.append("(없음)\n");
        for (Map.Entry<String, Integer> e : perDevice.entrySet()) {
            sb.append("- ").append(e.getKey()).append(": ").append(e.getValue()).append("번\n");
        }
        sb.append("\n## 원인별 횟수\n");
        if (perReason.isEmpty()) sb.append("(없음)\n");
        for (Map.Entry<String, Integer> e : perReason.entrySet()) {
            sb.append("- ").append(e.getKey()).append(": ").append(e.getValue()).append("번\n");
        }
        sb.append("\n네트워크 알림 합계: ").append(net).append("번\n");

        return sb.toString();
    }
}
