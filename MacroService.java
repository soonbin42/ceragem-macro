package com.jinanhealing.ceragemmacro;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Path;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 세라젬 IoT 앱 화면을 읽어서 대신 눌러 주는 접근성 서비스.
 * 고정 대기 대신 "원하는 화면 요소가 나타날 때까지" 기다렸다가 동작한다.
 */
public class MacroService extends AccessibilityService {

    public static final int MODE_ON = 1;
    public static final int MODE_RUN = 2;
    public static final int MODE_OFF = 3;
    public static final int MODE_ON_RUN = 4;
    public static final int MODE_CHANGE = 5;
    public static final int MODE_CHANGE_FAST = 6;
    public static final int MODE_CHANGE_SLOW = 7;

    /** 수정 사항 적용: 선택을 바꾼 기기만 — 새로 고른 칸은 시작, 해제한 칸은 멈춤 */
    public static final int MODE_APPLY = 8;

    /** 점검: 세라젬 앱 화면을 읽어 일괄조작이 알고 있는 상태와 비교(아무것도 누르지 않음) */
    public static final int MODE_CHECK = 9;

    /** (내부) 복부(2번 페이지)만 멈춤 — 수정 사항 적용의 한 단계 */
    public static final int MODE_STOP_ABD = 10;

    /** 온열(온도 창): 끄기=전부 0 · 기본=44·44·44·37 · 높게=전부 50 · 복부만 높게=맨 아래 칸만 50. 점검은 온도 창을 열지 않는다. */
    public static final int MODE_HEAT_OFF = 11;

    public static final int MODE_HEAT_BASE = 12;
    public static final int MODE_HEAT_HIGH = 13;
    public static final int MODE_HEAT_ABD = 14;

    public static boolean isHeatMode(int mode) {
        return mode >= MODE_HEAT_OFF && mode <= MODE_HEAT_ABD;
    }

    /** 수정 사항 적용에서 할 단계(끄기 / 켜기 / 실행). 앱 화면에서 고른 값. */
    public static volatile boolean applyOff = true, applyOn = true, applyRun = true;

    private static final String[] SPEED_LABELS = {"저속", "정속", "고속"};

    /** 이번에 실행할 페이지를 직접 지정(없으면 기기에서 고른 척추·복부). 수정 사항 적용의 '실행' 단계에서 사용 */
    private volatile List<String> pagesOverride = null;

    /** 이번 실행에만 쓰는 속도(모드 변경 저속/정속/고속). 비어 있으면 설정값. */
    private volatile String speedOverride = "";

    public static volatile MacroService instance;

    private static final String ID_POWER_OFF = "kr.co.ceragem.iot:id/do_power_off";
    private static final String ID_PLAY = "kr.co.ceragem.iot:id/control_play";
    private static final String ID_MODE_PAGES = "kr.co.ceragem.iot:id/summary_graph_pages";
    private static final String ID_MODE_TITLE = "kr.co.ceragem.iot:id/page_widget_03";
    private static final String ID_PROGRESS = "kr.co.ceragem.iot:id/massage_progress_message";
    private static final String ID_DETAIL_PAGES = "kr.co.ceragem.iot:id/master_v_pages";
    private static final String ID_DETAIL_BACK = "kr.co.ceragem.iot:id/do_back";

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean running = false;
    private volatile boolean stopRequested = false;
    private Toast lastToast;

    /** 0 안정 · 1 보통 · 2 빠름 */
    private volatile int speed = 2;

    private long lastVolDown = 0;

    // ---- 문제 리포트(실패·앱 재실행 이유 기록)
    private final StringBuilder diag = new StringBuilder();
    private int issues = 0;
    private int diagAlwaysSnap = 0;

    /** 이번 단계에서 '네트워크 연결안됨' 기기를 바로 조치(앱 재실행)하는 기회를 이미 썼는지 — 처음 한 기기만 바로 조치한다 */
    private volatile boolean netInlineUsed = false;

    /** 정상 기기를 다 한 뒤 문제 기기를 다시 확인하는 중 (이때는 바로 조치하고, 안 되면 건너뜀) */
    private volatile boolean netRetryPass = false;

    /** 방금 전원 켜기를 눌렀으므로 목록의 '전원 꺼짐' 글자를 믿지 않는다 */
    private volatile boolean afterPowerOn = false;

    private String relaunchReason = "처음 시작";

    /** 속도에 따라 대기 시간을 고른다. */
    private long pick(long safe, long normal, long fast) {
        return speed <= 0 ? safe : speed == 1 ? normal : fast;
    }

    private interface Finder {
        AccessibilityNodeInfo find();
    }

    private static class Result {
        static final int OK = 0, SKIP = 1, FAIL = 2;
        final int kind;
        final String msg;

        /** ▶처럼 두 번 누르면 반대로 동작하는 버튼을 이미 눌렀으면 자동 재시도하지 않는다. */
        boolean noRetry = false;
        int[][] heatPending;
        boolean returnWarning;

        Result(int kind, String msg) {
            this.kind = kind;
            this.msg = msg;
        }

        Result noRetry() {
            noRetry = true;
            return this;
        }

        /** 이 결과로 알게 된 기기 상태 변화(Config.ST_* 비트): 켜진 것 / 꺼진 것 */
        int setBits = 0, clearBits = 0;

        /** 점검 결과: 실제 상태 비트(-1 = 읽지 못함) */
        int actual = -1;

        /** 적용에서 고르지 않은 단계가 필요해 다 못 했으면 true → 계속 '수정됨'으로 둔다 */
        boolean keepModified = false;

        /** ▶/전원 버튼은 눌렀지만 화면이 바뀐 것을 보지 못함 (수정 사항 적용에서 다시 확인하는 데 씀) */
        boolean unverified = false;

        /** 기기 상태 때문에 생긴 예상된 실패(예: 전원 꺼짐) — 재시도·리포트 안 함. */
        boolean expected = false;

        Result expected() {
            expected = true;
            noRetry = true;
            return this;
        }

        /** 네트워크 연결안됨 — 지금은 건너뛰고 정상 기기를 다 한 뒤 마지막에 다시 확인할 기기 */
        boolean deferred = false;

        static Result deferredResult(String m) {
            Result r = new Result(FAIL, m);
            r.deferred = true;
            r.expected = true;
            r.noRetry = true;
            return r;
        }

        static Result ok(String m) {
            return new Result(OK, m);
        }

        static Result skip(String m) {
            return new Result(SKIP, m);
        }

        static Result fail(String m) {
            return new Result(FAIL, m);
        }
    }

    // ---------------------------------------------------------------- 생명주기

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        stopRequested = true;
        if (instance == this) instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        stopRequested = true;
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {}

    /** 실행 중 볼륨 아래 버튼 = 중지. */
    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (running && event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                long now = android.os.SystemClock.elapsedRealtime();
                if (lastVolDown > 0 && now - lastVolDown < 1500) {
                    stopRequested = true;
                    toast("중지합니다 — 지금 기기까지만 하고 멈춰요");
                } else {
                    toast("한 번 더 누르면 중지해요");
                }
                lastVolDown = now;
            }
            return true;
        }
        return false;
    }

    public boolean isRunning() {
        return running;
    }

    public static String modeLabel(int mode) {
        switch (mode) {
            case MODE_ON:
                return "켜기";
            case MODE_RUN:
                return "실행";
            case MODE_OFF:
                return "끄기";
            case MODE_ON_RUN:
                return "켜고 바로 실행";
            case MODE_CHANGE:
                return "모드 변경";
            case MODE_CHANGE_FAST:
                return "모드 변경(고속)";
            case MODE_CHANGE_SLOW:
                return "모드 변경(저속)";
            case MODE_APPLY:
                return "수정 사항 적용";
            case MODE_CHECK:
                return "점검";
            case MODE_STOP_ABD:
                return "복부 멈춤";
            case MODE_HEAT_OFF:
                return "온열 끄기";
            case MODE_HEAT_BASE:
                return "온열 기본";
            case MODE_HEAT_HIGH:
                return "온열 높게";
            case MODE_HEAT_ABD:
                return "복부만 높게";
            default:
                return "?";
        }
    }

    // ---------------------------------------------------------------- 실행

    public synchronized boolean start(final int mode) {
        return start(mode, "");
    }

    /** speed: 모드 변경 때 이번에만 쓸 속도("저속" / "정속" / "고속"). 비우면 설정값. */
    public synchronized boolean start(final int mode, final String speedLabel) {
        if (running) return false;
        if (mode < MODE_ON || mode > MODE_HEAT_ABD) return false;
        lastVolDown = 0;
        running = true;
        stopRequested = false;
        speedOverride =
                mode == MODE_CHANGE_FAST
                        ? "고속"
                        : mode == MODE_CHANGE_SLOW ? "저속" : (speedLabel == null ? "" : speedLabel);
        new Thread(
                        () -> {
                            String report;
                            PowerManager.WakeLock wl = null;
                            try {
                                // 실행 중 화면이 꺼지면 터치가 안 되므로 화면을 켜 둔다(최대 15분)
                                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                                if (pm != null) {
                                    wl =
                                            pm.newWakeLock(
                                                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                                                            | PowerManager.ACQUIRE_CAUSES_WAKEUP,
                                                    "ceragem:run");
                                    wl.acquire(15 * 60 * 1000L);
                                }
                            } catch (Throwable ignored) {
                            }
                            try {
                                if (mode == MODE_ON_RUN) {
                                    report = runAll(MODE_ON);
                                    if (!stopRequested) report = report + "\n" + runAll(MODE_RUN);
                                } else {
                                    report = runAll(mode);
                                }
                            } catch (Throwable t) {
                                report = "오류가 발생했어요: " + t;
                            } finally {
                                running = false;
                                try {
                                    if (wl != null && wl.isHeld()) wl.release();
                                } catch (Throwable ignored) {
                                }
                            }
                            showInApp(report, null);
                        },
                        "ceragem-macro")
                .start();
        return true;
    }

    private String runAll(int mode) {
        Config c = Config.load(this);
        speed = c.speed;
        List<Integer> devices = devicesFor(c, mode);
        if (devices.isEmpty()) return mode == MODE_APPLY ? "수정한 기기가 없어요." : "선택된 기기가 없어요.";
        // 점검 다음 동작을 시작하면 '달랐던 곳' 표시는 지운다
        if (mode != MODE_CHECK && !isHeatMode(mode) && !c.diffDevs.isEmpty())
            Config.setDiffDevs(this, new ArrayList<Integer>());
        return new BatchRun(c, mode, devices).execute();
    }

    private final class BatchRun {
        final Config c;
        final int mode;
        final List<Integer> devices;
        final List<Integer> queue;
        final java.util.Map<Integer, Integer> expectedBefore;
        long t0 = android.os.SystemClock.elapsedRealtime();
        // 점검: 점검 전에 일괄조작이 알고 있던 상태 / 점검으로 알게 된 실제 상태
        final java.util.Map<Integer, Integer> actualNow = new java.util.TreeMap<>();
        final List<Integer> doneDevices = new ArrayList<>(); // 실패하지 않은 기기(기준 선택 갱신용)
        final List<Integer> poweredOnNow = new ArrayList<>(); // 켜기에서 전원 버튼을 실제로 누른 기기
        // 처리 순서: 번호 순서. '네트워크 연결안됨' 기기는 맨 뒤로 미뤄 정상 기기를 먼저 한다.
        final java.util.Set<Integer> retrying = new java.util.TreeSet<>();
        // 실행인데 꺼져 있던 기기: 먼저 켜 두고(켜지는 것은 기다리지 않음) 실행은 다른 기기를 한 뒤로 미룬다
        final java.util.Map<Integer, Result> heatChecks = new java.util.LinkedHashMap<>();
        final java.util.Map<Integer, ApplyState> pendingRun = new java.util.LinkedHashMap<>();
        final java.util.Set<Integer> powerOnTried = new java.util.TreeSet<>();
        final Result[] ponOut = new Result[1];
        StringBuilder lines = new StringBuilder();
        int ok = 0, skip = 0, fail = 0;
        boolean relaunch = true; // 처음 한 번만 앱을 새로 연다

        BatchRun(Config config, int action, List<Integer> targets) {
            c = config;
            mode = action;
            devices = targets;
            queue = new ArrayList<>(devices);
            expectedBefore = new java.util.TreeMap<>(c.status);
        }

        String execute() {
            netInlineUsed = false;
            netRetryPass = false;
            diag.setLength(0);
            netAlerts = 0;
            issues = 0;
            diagAlwaysSnap = 0;
            relaunchReason = "처음 시작";
            log(
                    "시작: "
                            + modeTitle(mode)
                            + " · 기기 "
                            + devices
                            + " · 속도 "
                            + speed
                            + " · 척추 선택 "
                            + c.selSpine
                            + " · 복부 선택 "
                            + c.selAbd);
            if (mode == MODE_APPLY) {
                // 수정 사항 적용: 기기마다 끝까지 하지 않고 단계별로 묶어서 한다 (모두 끄기 → 10초 → 모두 켜기 → 실행)
                java.util.Map<Integer, Result> res = runApplyBatch(c, devices);
                if (stopRequested) lines.append("⏹ 사용자가 중지함\n");
                for (int dev : devices) {
                    addResult(dev, c.deviceName(dev), res.get(dev));
                }
            } else {
                for (int k = 0; k < queue.size(); k++) {
                    if (stopRequested) {
                        lines.append("⏹ 사용자가 중지함\n");
                        break;
                    }
                    processDevice(k);
                }
            }
            for (int dev : heatChecks.keySet()) {
                String name = c.deviceName(dev);
                Result last = heatChecks.get(dev);
                log("── " + name + " (온열 마지막 확인)");
                if (!stopRequested) {
                    last = finalHeatCheck(name, mode, last, relaunch);
                    logResult(name, last);
                    relaunch = stopRequested || !returnToList(c);
                }
                addResult(dev, name, last);
            }
            // 켜기만 하고 중지돼서 실행하지 못한 기기
            for (int d : pendingRun.keySet()) {
                lines.append("❌ ").append(c.deviceName(d)).append(" — 전원은 켰지만 실행하지 못함 (중지)\n");
                fail++;
            }
            // 골라 둔 속도는 '모드 변경'을 누른 뒤 한 번의 실행·적용에만 쓴다
            if ((mode == MODE_RUN || mode == MODE_APPLY) && c.speedPending && !stopRequested) {
                Config.setSpeedPending(MacroService.this, false);
            }
            if (stopRequested && lines.indexOf("⏹") < 0) lines.append("⏹ 사용자가 중지함\n");
            return summary();
        }

        private void processDevice(int k) {
            String name = c.deviceName(queue.get(k));
            toast((k + 1) + "/" + queue.size() + "  " + name + "  " + modeLabel(mode) + " 중…");
            final int dev = queue.get(k);
            final boolean retryPass = retrying.contains(dev);
            log("── " + name + (retryPass ? " (네트워크 문제 기기 — 마지막 확인)" : ""));
            netRetryPass = retryPass;
            final ApplyState pend = pendingRun.remove(dev);
            Result r = firstAttempt(dev, name, pend);
            for (int attempt = 0; attempt < 2; attempt++) {
                if (attempt == 1) {
                    toast(name + " 다시 시도");
                    relaunchReason = name + " 재시도 (" + r.msg + ")";
                    r = doDevice(c, mode, name, true, dev);
                    if (mode == MODE_OFF && r.unverified) r = Result.fail(r.msg).noRetry();
                }
                int po =
                        pend == null
                                ? powerOnForRun(
                                        c, mode, r, name, dev, pendingRun, powerOnTried, ponOut)
                                : 0;
                if (po == 3) r = ponOut[0];
                if (po == 2) {
                    // 켰다 → 실행은 뒤로 (네트워크 문제 기기보다는 앞)
                    insertPending(queue, retrying, k, dev);
                    relaunch = stopRequested || !returnToList(c);
                    return;
                }
                if (po == 1 || r.deferred) {
                    queue.add(dev);
                    retrying.add(dev);
                    relaunch = false; // 방금 목록에서 건너뜀(또는 앱을 새로 열었음) → 목록 화면
                    return;
                }

                if (attempt == 1) {
                    if (r.heatPending != null || r.returnWarning) {
                        logResult(name, r);
                    } else if (r.kind == Result.FAIL) {
                        log("❌ 재시도도 실패: " + r.msg);
                        snapshot(name + " 재시도 실패 직후");
                    } else {
                        log("재시도 결과: " + r.msg);
                    }
                    break;
                }
                logResult(name, r);
                if (r.kind != Result.FAIL || r.noRetry || stopRequested) break;
            }
            finishDevice(k, dev, name, r);
        }

        private Result firstAttempt(int dev, String name, ApplyState pend) {
            Result r;
            if (pend != null) {
                // 앞서 켜 둔 기기: 켠 지 일정 시간이 지난 뒤에 실행한다 (켠 직후 ▶는 먹지 않고 기기가 도로 꺼짐)
                netRetryPass = true; // 네트워크 문제가 또 나와도 더 미루지 않고 한 번만 확인
                log("앞서 켜 둔 기기 — 이제 실행");
                boolean[] relp = {relaunch};
                r = runStartLadder(c, pend, dev, name, relp);
                relaunch = relp[0];
                if (!r.deferred) r = prefixed(r, "전원 켬 → ");
            } else {
                r = doDevice(c, mode, name, relaunch, dev);
                if (mode == MODE_OFF && r.unverified) r = Result.fail(r.msg).noRetry();
            }

            return r;
        }

        private void finishDevice(int k, int dev, String name, Result r) {
            relaunch = stopRequested || !returnToList(c);
            if (relaunch && !stopRequested && k < queue.size() - 1) {
                issues++;
                relaunchReason = name + " 뒤 목록으로 돌아오지 못함";
                log("⚠ 뒤로가기 3번으로도 목록에 못 돌아옴 → 다음 기기에서 세라젬 앱을 새로 엶");
                snapshot(name + " 뒤 목록 복귀 실패");
            }
            if (r.heatPending != null) {
                heatChecks.put(dev, r);
                return;
            }
            recordStatus(dev, r);
            addResult(dev, name, r);
        }

        private void logResult(String name, Result r) {
            if (r.heatPending != null) {
                log("온열 마지막 확인 예정 " + r.msg);
                return;
            }
            if (r.returnWarning) {
                issues++;
                log("⚠ " + r.msg);
            } else if (r.kind == Result.FAIL && stopRequested) {
                log("⏹ 중지 요청으로 멈춤: " + r.msg);
            } else if (r.kind == Result.FAIL && r.expected) {
                log("❌ " + r.msg + " (기기 상태라 재시도 안 함)");
            } else if (r.kind == Result.FAIL) {
                issues++;
                log("❌ 실패: " + r.msg + (r.noRetry ? " (재시도 안 함)" : ""));
                snapshot(name + " 실패 직후");
            } else if (r.kind != Result.FAIL) {
                log("결과: " + r.msg);
            }
        }

        private void recordStatus(int dev, Result r) {
            if (mode == MODE_ON && r.kind == Result.OK) poweredOnNow.add(dev);
            // 기기 상태 기억 (화면의 켜짐/실행 색)
            if (mode == MODE_CHECK) {
                if (r.actual >= 0) {
                    actualNow.put(dev, r.actual);
                    Config.updateStatus(
                            MacroService.this, dev, r.actual, Config.ST_ALL & ~r.actual);
                }
            } else if (r.setBits != 0 || r.clearBits != 0) {
                Config.updateStatus(MacroService.this, dev, r.setBits, r.clearBits);
            }
        }

        private void addResult(int dev, String name, Result r) {
            if (r.kind == Result.OK) ok++;
            else if (r.kind == Result.SKIP) skip++;
            else fail++;
            if (r.kind != Result.FAIL && !r.keepModified) doneDevices.add(dev);
            lines.append(r.kind == Result.OK ? "✅ " : r.kind == Result.SKIP ? "➖ " : "❌ ")
                    .append(name)
                    .append(" — ")
                    .append(r.msg)
                    .append('\n');
        }

        private String summary() {
            String when = new SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA).format(new Date());
            long secs = (android.os.SystemClock.elapsedRealtime() - t0 + 500) / 1000;
            String[] sp = {"안정", "보통", "빠름"};
            String netNote =
                    netAlerts > 0
                            ? "\n⚠ 세라젬 앱 네트워크 알림 " + netAlerts + "번 (통신 불안정) — 자동으로 닫음\n"
                            : "";
            // 기준 선택 갱신: 실행 = 지금 선택을 더함 · 적용 = 선택과 똑같이 · 끄기 = 뺌
            if (mode == MODE_RUN || mode == MODE_ON_RUN)
                Config.baselineAdd(MacroService.this, c, doneDevices, expectedBefore);
            else if (mode == MODE_APPLY) Config.baselineSet(MacroService.this, c, doneDevices);
            else if (mode == MODE_OFF)
                Config.baselineSet(MacroService.this, c, doneDevices); // 꺼진 뒤에는 지금 선택이 기준
            else if (mode == MODE_ON)
                Config.baselineKeepSelected(
                        MacroService.this, c, poweredOnNow); // 새로 켠 기기: 해제한 부위는 기준에서 뺌
            if (mode == MODE_CHECK) lines.append(finishCheck(c, expectedBefore, actualNow));
            String summary =
                    "["
                            + when
                            + "] "
                            + modeTitle(mode)
                            + " ("
                            + sp[Math.max(0, Math.min(2, speed))]
                            + ", "
                            + secs
                            + "초)\n"
                            + "성공 "
                            + ok
                            + " · 건너뜀 "
                            + skip
                            + " · 실패 "
                            + fail
                            + "\n\n"
                            + lines
                            + netNote;
            boolean problem =
                    fail > 0 || issues > 0 || netAlerts > 0 || lines.indexOf("확인 안 됨") >= 0;
            if (problem) recordFailHistory(mode, when, secs, lines.toString());
            if (issues == 0) {
                MainActivity.lastIssueReport = buildReport(summary); // 문제가 없어도 진행 기록은 공유할 수 있게
            } else {
                String saved = saveIssueReport(summary);
                summary +=
                        "\n📝 문제 리포트 "
                                + issues
                                + (saved != null ? "건 저장 (" + saved + ")" : "건 파일 저장 실패")
                                + " — 아래 '진행 기록 공유'로 보내주세요";
            }
            return summary;
        }
    }

    /**
     * 실행인데 기기가 꺼져 있으면 먼저 전원을 켜고(켜지는 것은 기다리지 않음) 실행은 뒤로 미룬다.
     * 반환: 0 = 해당 없음 · 1 = 네트워크 문제로 마지막에 다시 · 2 = 켰음(실행은 pendingRun에 담음) · 3 = 켜기 실패(out[0]에 결과)
     */
    private int powerOnForRun(
            Config c,
            int mode,
            Result r,
            String name,
            int dev,
            java.util.Map<Integer, ApplyState> pendingRun,
            java.util.Set<Integer> tried,
            Result[] out) {
        if (mode != MODE_RUN
                || stopRequested
                || r.deferred
                || r.kind != Result.FAIL
                || !r.expected
                || r.msg == null
                || !r.msg.startsWith("전원이 꺼져 있음 — 먼저 켜기")) return 0;
        if (!tried.add(dev)) return 0; // 이미 한 번 켜 봤으면 더 켜지 않는다
        log("전원이 꺼져 있음 → 먼저 켜 두고, 켜지는 동안 다른 기기를 실행한 뒤 이 기기를 실행함");
        boolean relOn = !returnToList(c);
        Result on = stepOnce(c, MODE_ON, name, relOn, dev, null);
        if (!on.deferred && on.kind == Result.FAIL && !on.noRetry && !stopRequested) {
            log("켜기 실패 — 한 번 더: " + on.msg);
            on = stepOnce(c, MODE_ON, name, true, dev, null);
        }
        if (on.deferred) {
            tried.remove(dev); // 마지막 확인 때 다시 켜 본다
            return 1;
        }
        log("켜기: " + on.msg);
        if (on.setBits != 0 || on.clearBits != 0)
            Config.updateStatus(this, dev, on.setBits, on.clearBits);
        if (on.kind == Result.FAIL) {
            Result f = Result.fail("전원이 꺼져 있어 켜려 했지만 실패: " + on.msg);
            f.noRetry();
            f.expected = on.expected;
            out[0] = f;
            return 3;
        }
        ApplyState ps = new ApplyState();
        ps.plan = new ApplyPlan();
        ps.plan.startPg.addAll(c.pagesFor(dev));
        ps.onPressed = true;
        if (on.kind == Result.OK) ps.onAt = android.os.SystemClock.elapsedRealtime(); // 실제로 전원을 누른 경우만
        pendingRun.put(dev, ps);
        return 2;
    }

    /** 켜 둔 기기의 실행을 큐 뒤쪽에 넣는다 (네트워크 문제로 미뤄진 기기보다는 앞). */
    private static void insertPending(
            List<Integer> queue, java.util.Set<Integer> retrying, int k, int dev) {
        int ins = queue.size();
        for (int j = k + 1; j < queue.size(); j++) {
            if (retrying.contains(queue.get(j))) {
                ins = j;
                break;
            }
        }
        queue.add(ins, dev);
    }

    /** 결과 글자 앞에 말을 붙인 복사본 (상태 비트·플래그는 그대로). */
    private static Result prefixed(Result r, String pre) {
        Result n = new Result(r.kind, pre + r.msg);
        n.noRetry = r.noRetry;
        n.setBits = r.setBits;
        n.clearBits = r.clearBits;
        n.actual = r.actual;
        n.keepModified = r.keepModified;
        n.unverified = r.unverified;
        n.expected = r.expected;
        n.deferred = r.deferred;
        return n;
    }

    /** 모드마다 대상이 되는 기기: 켜기·끄기·실행 = 척추나 복부가 선택된 기기, 모드 변경 = 척추 선택, 적용 = 선택이 바뀐 기기, 점검 = 전부 */
    private List<Integer> devicesFor(Config c, int mode) {
        List<Integer> out = new ArrayList<>();
        for (int i = 1; i <= c.count; i++) {
            boolean sp = c.selSpine.contains(i), ab = c.selAbd.contains(i);
            if (mode == MODE_CHECK) out.add(i);
            else if (mode == MODE_APPLY) {
                if (c.modified(i)) out.add(i);
            } else if (mode == MODE_CHANGE
                    || mode == MODE_CHANGE_FAST
                    || mode == MODE_CHANGE_SLOW) {
                if (sp) out.add(i);
            } else if (sp || ab) out.add(i);
        }
        return out;
    }

    private static String modeTitle(int mode) {
        return (mode == MODE_APPLY || mode == MODE_CHECK || isHeatMode(mode) ? "" : "전체 ")
                + modeLabel(mode);
    }

    /** doDeviceInner 결과에 '이 기기가 켜졌다/꺼졌다'는 상태 변화를 덧붙이고, 수정 사항 적용·속도 변경을 이어 붙인다. */
    private Result doDevice(Config c, int mode, String name, boolean relaunch, int dev) {
        Result r = doDeviceInner(c, mode, name, relaunch, dev);
        if (mode == MODE_ON && r.kind != Result.FAIL) {
            r.setBits |= Config.ST_POWER;
            // 전원 버튼을 실제로 눌러 켠 기기는 아직 아무것도 안 돌고 있다 (이미 켜져 있어 건너뛴 경우는 그대로 둠)
            if (r.kind == Result.OK) r.clearBits |= Config.ST_SPINE | Config.ST_ABD;
        } else if (mode == MODE_OFF && r.kind != Result.FAIL && !r.unverified) {
            r.clearBits |= Config.ST_ALL;
            Config.setDevSpeed(this, dev, -1); // 전원을 끄면 속도도 처음으로
            c.devSpeed.remove(dev);
        }
        if (r.kind == Result.FAIL && r.expected && r.msg.contains("전원이 꺼져"))
            r.clearBits |= Config.ST_ALL;
        return r;
    }

    /**
     * 실행. '모드 변경'을 눌러 골라 둔 속도가 있으면(한 번만) 실행 전에 척추 모드(릴렉스)와 속도를 맞춘다.
     * 척추가 스캔 중일 때는 속도 버튼이 없어서 실행 뒤에는 바꿀 수 없다 → 아직 멈춰 있는 실행 전에 한다.
     * 모드 변경 실행에서는, 이미 작동 중이라고 알고 있는 부위의 ▶ 확인(복부 페이지 구경 등)은 생략한다.
     */
    private Result runWithSpeed(Config c, int dev) {
        final boolean modeRun = c.speedPending && c.lastSpeedIdx >= 0 && c.lastSpeedIdx <= 2;
        final int want = modeRun ? c.lastSpeedIdx : -1;
        List<String> pg = pagesOverride != null ? pagesOverride : c.pagesFor(dev);
        String speedMsg = "";
        if (modeRun && !stopRequested && c.selSpine.contains(dev) && pg.contains("1")) {
            speedMsg = prepareSpeed(c, dev, want);
        }
        if (speedMsg.contains("실패") || speedMsg.contains("못") || speedMsg.contains("확인 안 됨"))
            return Result.fail(speedMsg).noRetry();
        Result r = runMassage(c, dev);
        if (speedMsg.isEmpty()) return r;
        Result out = new Result(r.kind, r.msg + " / " + speedMsg);
        out.setBits = r.setBits;
        out.clearBits = r.clearBits;
        out.actual = r.actual;
        out.keepModified = r.keepModified;
        out.unverified = r.unverified;
        out.noRetry = r.noRetry;
        out.expected = r.expected;
        return out;
    }

    private String prepareSpeed(Config c, int dev, int want) {
        String speedMsg = "";
        showModePages();
        goToFirstPage();
        final String target =
                c.changeModeName == null || c.changeModeName.trim().isEmpty()
                        ? "릴렉스 모드"
                        : c.changeModeName.trim();
        final String no = c.changeModeNo == null ? "" : c.changeModeNo.trim();
        AccessibilityNodeInfo mb = findCenteredOrVisible(ID_MODES_BTN);
        if (mb == null) mb = findCenteredOrVisible(ID_SPINE_MODES_BTN);
        boolean modeOk =
                (mb != null && !no.isEmpty() && no.equals(norm(mb.getText())))
                        || isModeCentered(target);
        if (!modeOk) {
            // 목·어깨 등 다른 모드 → 릴렉스로 바꾸고 속도도 맞춘다
            speedOverride = SPEED_LABELS[want];
            try {
                Result sr = changeSpineMode(c);
                speedMsg = sr.kind == Result.FAIL ? "모드/속도 변경 실패: " + sr.msg : sr.msg;
                if (sr.kind != Result.FAIL && sr.msg.contains("속도 " + SPEED_LABELS[want])) {
                    Config.setDevSpeed(this, dev, want);
                    c.devSpeed.put(dev, want);
                }
            } finally {
                speedOverride = "";
            }
        } else if (c.devSpeedOf(dev) != want) {
            if (findCenteredOrVisible(ID_SPEED_BTN) == null) {
                log("속도 버튼이 보이지 않아 속도 변경은 건너뜀 (상태 '" + centeredPageTexts()[1] + "')");
                speedMsg = "속도 " + SPEED_LABELS[want] + " 변경 건너뜀(속도 버튼 없음)";
            } else {
                String sm = quickSpeed(want);
                if (("속도 " + SPEED_LABELS[want]).equals(sm)) {
                    Config.setDevSpeed(this, dev, want);
                    c.devSpeed.put(dev, want);
                }
                speedMsg = sm == null ? "속도 버튼 없음" : sm;
            }
        }
        return speedMsg;
    }

    /** 속도 버튼 → 저속/정속/고속 → ✓ 완료. 기다림을 최소로 한다. 속도 버튼이 없으면 null. */
    private String quickSpeed(int want) {
        String rid = "kr.co.ceragem.iot:id/speed_" + new String[] {"low", "constant", "high"}[want];
        AccessibilityNodeInfo btn = findCenteredOrVisible(ID_SPEED_BTN);
        if (stopRequested || btn == null || !clickNode(btn)) return "속도 버튼 못 누름";
        AccessibilityNodeInfo radio = waitFor(() -> findById(rid), 3000);
        if (radio == null
                || !radio.isVisibleToUser()
                || !radio.isEnabled()
                || (!radio.isChecked() && !clickNode(radio))) return "속도 선택 실패";
        if (waitFor(
                        () -> {
                            AccessibilityNodeInfo r = findById(rid);
                            return r != null && (r.isChecked() || r.isSelected()) ? r : null;
                        },
                        2000)
                == null) return "속도 선택 확인 실패";
        AccessibilityNodeInfo done = findById(ID_SHEET_DONE);
        if (done == null
                || !clickNode(done)
                || waitFor(
                                () ->
                                        findById(rid) == null
                                                ? findCenteredOrVisible(ID_SPEED_BTN)
                                                : null,
                                3000)
                        == null) return "속도 저장 확인 실패";
        return "속도 " + SPEED_LABELS[want];
    }

    private static class ApplyPlan {
        final List<Integer> steps = new ArrayList<>();
        final List<String> startPg = new ArrayList<>();
        boolean gated = false;
        boolean convert = false; // 척추+복부를 하던 기기를 복부만으로 바꾸는 경우 (꼼꼼히 확인하며 누르는 경우는 이것뿐)
    }

    private static class ApplyState {
        ApplyPlan plan;
        final StringBuilder msg = new StringBuilder();
        boolean anyOk, failed, noRetry, expected, onPressed;
        int doneSteps;
        long offAt;
        long onAt; // 전원 켜기를 누른 시각 (켠 직후엔 ▶가 먹지 않아서, 누르기 전에 이 시각부터 기다린다)
    }

    /** 전원을 켠 뒤 ▶를 누르기까지 기다리는 최소 시간(ms). 시도 순서(0,1,2)마다 늘린다. */

    /** 일반 실행(전원 켜기 뒤 바로 ▶): 켠 직후 ▶를 누르면 기기가 켜지다 도로 꺼져서, 켠 지 이만큼은 지난 뒤에 누른다. */
    private static final long READY_PLAIN_MS = 12000;

    /** 방금 켠 기기면, 켠 지 minMs가 지날 때까지 기다린다 (다른 기기를 켜고 오는 동안 지난 시간은 포함). */
    private void waitReadyAfterOn(ApplyState s, long minMs) {
        if (s.onAt <= 0) return;
        long wait = s.onAt + minMs - android.os.SystemClock.elapsedRealtime();
        if (wait <= 0) return;
        log("전원을 켠 지 얼마 안 돼 " + (wait / 1000 + 1) + "초 더 기다림 (켠 직후엔 ▶가 먹지 않음)");
        for (long w = 0; w < wait && !stopRequested; w += 250) sleep(250);
    }

    /**
     * 수정 사항 적용: 기기 하나의 변경을 단계(끄기 / 켜기 / 실행 / 복부 멈춤)로 나눈다.
     *  - 척추·복부 모두 해제 → 전원 끄기
     *  - 척추 해제(복부는 선택) → 전원 끄기 → 켜기 → 복부만 실행  (척추만 멈추는 방법이 없어서 전원을 껐다 켬)
     *  - 복부만 해제 → 복부 ▶를 눌러 멈춤
     *  - 새로 고른 부위 → (켜기) → 실행
     * 화면에서 고르지 않은 단계가 필요하면 그 기기는 그대로 두고 '수정됨'으로 남긴다.
     */
    private ApplyPlan planApply(Config c, int dev, boolean aOff, boolean aOn, boolean aRun) {
        boolean sp = c.selSpine.contains(dev), ab = c.selAbd.contains(dev);
        boolean bsp = c.effBaseSpine(dev), bab = c.effBaseAbd(dev); // 꺼져 있다고 알면 아무것도 안 돌던 것
        ApplyPlan p = new ApplyPlan();
        if (!sp && !ab) {
            if (bsp || bab) {
                if (aOff) p.steps.add(MODE_OFF);
                else p.gated = true;
            }
        } else if (bsp && !sp) {
            planAbdomenOnly(p, aOff, aOn, aRun);
        } else {
            if (bab && !ab) {
                if (aOff) p.steps.add(MODE_STOP_ABD);
                else p.gated = true;
            }
            if (sp && !bsp) p.startPg.add("1");
            if (ab && !bab) p.startPg.add("2");
            if (!p.startPg.isEmpty()) {
                if (aRun) {
                    if (aOn) p.steps.add(MODE_ON);
                    p.steps.add(MODE_RUN);
                } else {
                    p.gated = true;
                }
            }
        }
        return p;
    }

    private void planAbdomenOnly(ApplyPlan p, boolean aOff, boolean aOn, boolean aRun) {
        if (!aOff) {
            p.gated = true;
            return;
        }
        p.steps.add(MODE_OFF);
        if (!aOn || !aRun) {
            p.gated = true;
            return;
        }
        p.convert = true;
        p.steps.add(MODE_ON);
        p.startPg.add("2");
        p.steps.add(MODE_RUN);
    }

    private Result stepOnce(Config c, int m, String name, boolean rel, int dev, List<String> pg) {
        pagesOverride = pg;
        try {
            return doDevice(c, m, name, rel, dev);
        } finally {
            pagesOverride = null;
        }
    }

    private boolean phaseNeeds(ApplyState s, int phase) {
        if (s.failed) return false;
        if (phase == MODE_OFF)
            return s.plan.steps.contains(MODE_OFF) || s.plan.steps.contains(MODE_STOP_ABD);
        return s.plan.steps.contains(phase);
    }

    /**
     * 수정 사항 적용을 기기마다 순서대로 하지 않고 단계별로 묶어서 한다:
     *   1) 끄기가 필요한 기기를 모두 끈다 → 2) (끈 지 10초가 지나면) 모두 켠다 → 3) 켜진 기기에 차례로 실행.
     */
    private java.util.Map<Integer, Result> runApplyBatch(Config c, List<Integer> devices) {
        final boolean aOff = applyOff, aOn = applyOn, aRun = applyRun;
        java.util.Map<Integer, ApplyState> st = new java.util.LinkedHashMap<>();
        for (int d : devices) {
            ApplyState s = new ApplyState();
            s.plan = planApply(c, d, aOff, aOn, aRun);
            st.put(d, s);
        }
        boolean[] rel = {true};
        int[] phases = {MODE_OFF, MODE_ON, MODE_RUN};
        for (int phase : phases) {
            if (stopRequested) break;
            // 단계마다: 번호 순서로 하되 '네트워크 연결안됨' 기기는 맨 뒤로 미룬다 (처음 한 기기만 바로 조치)
            applyPhase(c, devices, st, phase, rel);
        }
        netRetryPass = false;
        java.util.Map<Integer, Result> out = new java.util.LinkedHashMap<>();
        for (int d : devices) {
            ApplyState s = st.get(d);
            int total = s.plan.steps.size();
            Result r;
            if (total == 0) {
                r = Result.skip(s.plan.gated ? "고른 단계로는 할 수 없음 — 수정됨으로 남김" : "바뀐 부분 없음");
                r.keepModified = s.plan.gated;
            } else if (!s.failed && s.doneSteps < total) {
                r = Result.fail((stopRequested ? "중지됨" : "적용 미완료")
                        + " (" + s.doneSteps + "/" + total + ") " + s.msg).noRetry();
                r.keepModified = true;
            } else if (s.failed) {
                r = Result.fail(s.msg.toString());
                r.noRetry();
                if (s.expected) r.expected();
                r.keepModified = true;
            } else {
                r = s.anyOk ? Result.ok(s.msg.toString()) : Result.skip(s.msg.toString());
                r.keepModified =
                        s.plan.gated; // 중간에 멈췄거나 못 한 단계가 있으면 '수정됨'으로 남김
            }
            out.put(d, r);
        }
        return out;
    }

    private void applyPhase(
            Config c,
            List<Integer> devices,
            java.util.Map<Integer, ApplyState> st,
            int phase,
            boolean[] rel) {
        final List<Integer> queue = new ArrayList<>();
        for (int d : devices) if (phaseNeeds(st.get(d), phase)) queue.add(d);
        final java.util.Set<Integer> retrying = new java.util.TreeSet<>();
        netInlineUsed = false;
        for (int qi = 0; qi < queue.size(); qi++) {
            if (stopRequested) break;
            final int d = queue.get(qi);
            ApplyState s = st.get(d);
            if (!phaseNeeds(s, phase)) continue;
            String name = c.deviceName(d);
            String pl = phase == MODE_OFF ? "끄기" : phase == MODE_ON ? "켜기" : "실행";
            final boolean retryPass = retrying.contains(d);
            toast(pl + " " + (qi + 1) + "/" + queue.size() + "  " + name);
            log("── " + name + " · " + pl + (retryPass ? " (네트워크 문제 기기 — 마지막 확인)" : ""));
            netRetryPass = retryPass;
            boolean deferred = applyPhaseStep(c, s, d, name, phase, rel);
            if (deferred) {
                queue.add(d);
                retrying.add(d);
                rel[0] = false;
                continue;
            }
            rel[0] = stopRequested || !returnToList(c);
            if (rel[0] && !stopRequested) {
                issues++;
                relaunchReason = name + " 뒤 목록으로 돌아오지 못함";
                log("⚠ 뒤로가기 3번으로도 목록에 못 돌아옴 → 다음 기기에서 세라젬 앱을 새로 엶");
            }
        }
    }

    /** 반환: 네트워크 연결안됨이라 지금은 건너뛰고 마지막에 다시 확인해야 하면 true */
    private boolean applyPhaseStep(
            Config c, ApplyState s, int dev, String name, int phase, boolean[] rel) {
        int m =
                phase == MODE_OFF
                        ? (s.plan.steps.contains(MODE_OFF) ? MODE_OFF : MODE_STOP_ABD)
                        : phase;
        String label = m == MODE_OFF ? "끄기" : m == MODE_ON ? "켜기" : m == MODE_RUN ? "실행" : "복부 멈춤";
        Result r = null;
        if (m == MODE_ON) {
            waitOffGap(s);
            if (stopRequested) return false;
            r = stepOnce(c, m, name, rel[0], dev, null);
            if (r.deferred) return true;
            if (r.kind != Result.FAIL) s.onPressed = true;
            if (r.kind == Result.OK)
                s.onAt = android.os.SystemClock.elapsedRealtime(); // 실제로 전원을 누른 경우만 (이미 켜져 있으면 기다릴 필요 없음)
        } else if (m == MODE_RUN) {
            r = runStartLadder(c, s, dev, name, rel);
            if (r.deferred) return true;
        } else {
            r = stopForApply(c, m, name, dev, rel);
            if (r != null && r.deferred) return true;
        }
        if (r != null) recordStep(s, dev, name, m, label, r);
        return false;
    }

    private Result stopForApply(Config c, int m, String name, int dev, boolean[] rel) {
        Result r = null;
        // 끄기 / 복부 멈춤: 바뀌는 것을 잠깐 보고, 안 바뀌면 목록으로 갔다가 다시 확인 → 그래도 안 바뀌면 앱을 새로 열어 확인
        for (int a = 0; a < 3 && !stopRequested; a++) {
            if (a == 1) rel[0] = !returnToList(c);
            if (a == 2) rel[0] = true;
            r = stepOnce(c, m, name, rel[0], dev, null);
            if (r.deferred || r.noRetry || !r.unverified) break;
            log("꺼짐이 확인되지 않아 " + (a == 0 ? "목록으로 돌아가 다시 확인" : "앱을 새로 열어 다시 확인"));
        }
        if (r != null && r.deferred) return r;
        if (r != null && r.unverified) {
            r = Result.fail("전원 버튼을 눌렀지만 꺼짐이 확인되지 않음");
            r.noRetry();
        }
        return r;
    }

    private void recordStep(ApplyState s, int dev, String name, int m, String label, Result r) {
        if (r.setBits != 0 || r.clearBits != 0)
            Config.updateStatus(this, dev, r.setBits, r.clearBits);
        if (s.msg.length() > 0) s.msg.append(" → ");
        s.msg.append(label).append(": ").append(r.msg);
        if (m == MODE_OFF && r.kind == Result.OK) s.offAt = android.os.SystemClock.elapsedRealtime();
        if (r.kind == Result.FAIL) {
            s.failed = true;
            if (r.noRetry) s.noRetry = true;
            if (r.expected) s.expected = true;
            if (!stopRequested) {
                issues++;
                log("❌ " + label + " 실패: " + r.msg);
                snapshot(name + " " + label + " 실패 직후");
            }
        } else {
            if (r.kind == Result.OK) s.anyOk = true;
            s.doneSteps++;
        }
    }

    /** 끈 지 10초가 안 지났으면 기다린다 (끈 직후에 켜기를 누르면 먹지 않음). */
    private void waitOffGap(ApplyState s) {
        if (s.offAt <= 0) return;
        long wait = s.offAt + 10500 - android.os.SystemClock.elapsedRealtime();
        if (wait <= 0) return;
        log("전원을 끈 지 10초가 안 지나 " + (wait / 1000 + 1) + "초 기다림");
        for (long w = 0; w < wait && !stopRequested; w += 250) sleep(250);
    }

    /** 켜기 이후 준비 시간을 지킨다. 시작 확인 실패 시 중복 토글하지 않는다. */
    private Result runStartLadder(Config c, ApplyState state, int dev, String name, boolean[] rel) {
        waitReadyAfterOn(state, state.plan.convert ? 20000 : READY_PLAIN_MS);
        if (stopRequested) return Result.fail("중지됨").noRetry();
        afterPowerOn = state.onPressed;
        try {
            return stepOnce(c, MODE_RUN, name, rel[0], dev, state.plan.startPg);
        } finally {
            afterPowerOn = false;
        }
    }

    private Result doDeviceInner(Config c, int mode, String name, boolean relaunch, int dev) {
        if (stopRequested) return Result.fail("중지됨").noRetry();
        if (relaunch && !launchTarget()) return Result.fail("세라젬 IoT 앱을 열 수 없음");

        AccessibilityNodeInfo card = findCard(c, name, relaunch);
        if (stopRequested) return Result.fail("중지됨");
        if (card == null) return Result.fail("목록에서 기기를 찾지 못함");

        String status = collectText(card);
        log("목록 카드: " + clean(status));
        if (isNetDown(status)) {
            // 목록에 '네트워크 연결안됨' — 이 상태에서 기기 화면을 열면 엉뚱한 버튼을 누르게 된다.
            if (!netRetryPass && netInlineUsed) {
                // 이미 한 기기를 조치해 봤으면, 이 기기는 건드리지 않고 정상 기기를 먼저 한다
                log("⚠ 네트워크 연결안됨 — 정상 기기를 먼저 하고 마지막에 다시 확인");
                return Result.deferredResult("네트워크 연결안됨 — 마지막에 다시 확인");
            }
            if (!netRetryPass) netInlineUsed = true;
            AccessibilityNodeInfo up = recoverNetDown(c, name);
            if (stopRequested) return Result.fail("중지됨");
            if (up == null) {
                if (!netRetryPass) return Result.deferredResult("네트워크 연결안됨 — 마지막에 다시 확인");
                return Result.fail("네트워크 연결안됨 — 마지막에 다시 열어 봤지만 연결 안 돼서 건너뜀 (직접 확인)").expected();
            }
            card = up;
            status = collectText(card);
            log("목록 카드: " + clean(status));
        }
        Result blocked = cardStatus(mode, status);
        if (blocked != null) return blocked;
        blocked = openDevice(c, name, card);
        if (blocked != null) return blocked;
        return controlDevice(c, mode, dev);
    }

    private Result cardStatus(int mode, String status) {
        // 목록의 상태 글자는 앱을 막 열었을 때 '사용 가능'으로 먼저 나왔다가 늦게 '(전원 꺼짐)'으로 바뀐다.
        // 그래서 '전원 꺼짐'만 믿고, 켜짐 여부는 기기 화면에서 판단한다.
        boolean off = status.contains("전원 꺼짐");
        if (isHeatMode(mode) && off) return Result.skip("전원 꺼짐 — 온열 변경 생략");
        if (mode == MODE_ON) {
            // 목록만 보고 '이미 켜짐'으로 건너뛰지 않는다
        } else if (mode == MODE_OFF) {
            if (off) return Result.skip("이미 꺼져 있음");
        } else if (mode == MODE_CHECK) {
            if (off) {
                Result r = Result.skip("전원 꺼짐");
                r.actual = 0;
                return r;
            }
        } else if (mode == MODE_STOP_ABD) {
            // 멈추기만 하면 되는데 이미 꺼져 있으면 할 일이 없다
            if (off) {
                Result r = Result.skip("이미 꺼져 있어 멈출 것 없음");
                r.clearBits = Config.ST_ALL;
                return r;
            }
        } else {
            // 방금 전원 켜기를 눌렀다면 목록 글자가 아직 '전원 꺼짐'일 수 있으니 기기 화면에서 판단한다
            if (off && !afterPowerOn) return Result.fail("전원이 꺼져 있음 — 먼저 켜기").expected();
        }
        return null;
    }

    private Result openDevice(Config c, String name, AccessibilityNodeInfo card) {
        // 기기 화면이 열렸는지: 꺼진 화면(가운데 전원) 또는 켜진 화면(오른쪽 위 전원·▶·뒤로) 중 하나.
        // 네트워크 알림 창이 터치를 가로채면 목록에 그대로 있으므로 카드를 다시 누른다(최대 3번).
        AccessibilityNodeInfo detail = null;
        for (int attempt = 1; attempt <= 3 && detail == null && !stopRequested; attempt++) {
            if (attempt > 1) {
                if (!isListScreen(c)) break;
                AccessibilityNodeInfo again = findExactText(name);
                if (again == null || !again.isVisibleToUser()) break;
                card = containerOf(again);
                log("기기 화면이 안 열려 카드 다시 누름 (" + attempt + "번째)");
            }
            if (!clickNode(card)) return Result.fail("기기 카드를 누르지 못함");
            detail =
                    waitFor(
                            () -> {
                                AccessibilityNodeInfo n = findById(c.powerId);
                                if (n == null) n = findById(ID_POWER_OFF);
                                if (n == null) n = findById(ID_PLAY);
                                if (n == null) n = findById(ID_DETAIL_PAGES);
                                if (n == null) n = findById(ID_DETAIL_BACK);
                                if (n == null) n = textContaining("연결이 해제");
                                return n;
                            },
                            attempt < 3 ? 5000 : 8000);
        }
        if (detail == null) {
            Result lost = checkDisconnected();
            if (lost != null) return lost;
            return Result.fail("기기 화면이 열리지 않음");
        }
        log("기기 화면 열림 (" + detail.getViewIdResourceName() + ")");
        return checkDisconnected();
    }

    private Result controlDevice(Config c, int mode, int dev) {
        AccessibilityNodeInfo title = findById("kr.co.ceragem.iot:id/screen_widget_01");
        if (title != null && title.isVisibleToUser() && title.getText() != null
                && !title.getText().toString().trim().isEmpty()
                && !c.deviceName(dev).equals(title.getText().toString().trim()))
            return Result.fail("선택 기기와 열린 화면의 이름이 다름").noRetry();
        if (mode == MODE_ON) return powerOn(c);
        if (mode == MODE_OFF) return powerOff();
        Result blocked = checkPower(mode);
        if (blocked != null) return blocked;
        if (mode == MODE_CHANGE || mode == MODE_CHANGE_FAST || mode == MODE_CHANGE_SLOW)
            return changeSpineMode(c);
        if (mode == MODE_CHECK) return checkDevice(c);
        if (mode == MODE_STOP_ABD) return stopAbdomen(c);
        if (isHeatMode(mode)) {
            if (!heatDeviceMatches(c.deviceName(dev)))
                return Result.fail("온열 대상 기기 이름 확인 실패").noRetry();
            Result heat = setHeat(c.deviceName(dev), mode);
            return heat.kind == Result.FAIL ? heat.noRetry() : heat;
        }
        return runWithSpeed(c, dev);
    }

    private boolean heatDeviceMatches(String name) {
        return waitFor(() -> {
            AccessibilityNodeInfo title = findById("kr.co.ceragem.iot:id/screen_widget_01");
            if (title == null || !title.isVisibleToUser() || title.getText() == null) return null;
            return name.equals(title.getText().toString().trim()) ? title : null;
        }, 2500) != null;
    }

    private Result checkPower(int mode) {
        sleep(pick(500, 300, 150));
        if (mode == MODE_RUN && afterPowerOn) {
            waitAfterPowerOn();
        }
        if (visibleText("전원을 켜 주세요") != null || visibleText("전원을 켜주세요") != null) {
            if (isHeatMode(mode)) return Result.skip("전원 꺼짐 — 온열 변경 생략");
            if (mode == MODE_CHECK) {
                Result r = Result.skip("전원 꺼짐");
                r.actual = 0;
                return r;
            }
            if (mode == MODE_STOP_ABD) {
                Result r = Result.skip("이미 꺼져 있어 멈출 것 없음");
                r.clearBits = Config.ST_ALL;
                return r;
            }
            return Result.fail("전원이 꺼져 있음 — 먼저 켜기").expected();
        }
        if (mode == MODE_RUN && textContaining("켜는 중") != null) {
            log("기기가 켜지는 중 — 켜질 때까지 기다림");
            waitFor(() -> textContaining("켜는 중") == null ? targetRoot() : null, 15000);
            sleep(pick(800, 500, 300));
        }
        return null;
    }

    private void waitAfterPowerOn() {
        // 방금 켠 기기: 켜지는 중이면 다 켜질 때까지(최대 12초) 기다린다. 아직 꺼진 화면이면 바로 아래에서 처리.
        waitFor(
                () -> {
                    boolean msg =
                            visibleText("전원을 켜 주세요") != null || visibleText("전원을 켜주세요") != null;
                    boolean booting = textContaining("켜는 중") != null;
                    AccessibilityNodeInfo b = findById(ID_POWER_OFF);
                    if (b != null && b.isVisibleToUser() && !msg && !booting) return b;
                    if (msg && !booting) return targetRoot();
                    return null;
                },
                12000);
    }

    private Result powerOn(Config c) {
        // 화면 내용이 다 뜰 때까지: 가운데 전원(꺼짐) 또는 오른쪽 위 전원(켜짐)이 보일 때까지 기다린다
        waitFor(
                () -> {
                    AccessibilityNodeInfo a1 = findById(c.powerId);
                    if (a1 != null && a1.isVisibleToUser()) return a1;
                    AccessibilityNodeInfo a2 = findById(ID_POWER_OFF);
                    if (a2 != null && a2.isVisibleToUser()) return a2;
                    return textContaining("켜는 중");
                },
                3000);
        sleep(pick(500, 250, 100));
        if (textContaining("켜는 중") != null) return Result.skip("이미 켜는 중");
        // findById는 화면에 안 보이는 버튼도 돌려줄 수 있다 → 켜진 기기에서 숨은 버튼을 눌러 꺼 버리지 않도록
        // '보이는' 가운데 전원 버튼일 때만 누른다
        AccessibilityNodeInfo power = findById(c.powerId);
        if (power != null && !power.isVisibleToUser()) power = null;
        boolean offMsg = visibleText("전원을 켜 주세요") != null || visibleText("전원을 켜주세요") != null;
        AccessibilityNodeInfo onBtn = findById(ID_POWER_OFF);
        boolean onScreen = onBtn != null && onBtn.isVisibleToUser();
        if (power == null && !offMsg) {
            return onScreen ? Result.skip("이미 켜져 있음") : Result.fail("기기 상태를 확인하지 못함");
        }
        if (power == null) return Result.fail("가운데 전원 버튼을 찾지 못함");
        if (onScreen && !offMsg) return Result.skip("이미 켜져 있음");
        if (!clickNode(power)) return Result.fail("전원 버튼을 누르지 못함");
        return confirmPowerOn();
    }

    private Result confirmPowerOn() {
        AccessibilityNodeInfo powered =
                waitFor(
                        () -> {
                            AccessibilityNodeInfo powerOffNode = findById(ID_POWER_OFF);
                            if (powerOffNode != null
                                    && powerOffNode.isVisibleToUser()
                                    && visibleText("전원을 켜 주세요") == null
                                    && visibleText("전원을 켜주세요") == null) return powerOffNode;
                            return textContaining("켜는 중");
                        },
                        6000);
        return powered == null
                ? Result.fail("전원 켜짐 확인 실패").noRetry()
                : Result.ok("전원 켜짐 또는 켜는 중 확인");
    }

    private Result powerOff() {
        sleep(pick(800, 400, 200));
        if (visibleText("전원을 켜 주세요") != null || visibleText("전원을 켜주세요") != null) {
            return Result.skip("이미 꺼져 있음");
        }
        AccessibilityNodeInfo offBtn = findOffButton();
        if (offBtn != null && !offBtn.isVisibleToUser()) {
            // 마사지 진행 화면이 앞에 있으면 첫 화면으로 되돌린 뒤 다시 찾는다
            AccessibilityNodeInfo pages = findById(ID_DETAIL_PAGES);
            if (pages != null) {
                pages.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
                sleep(pick(1200, 900, 700));
                AccessibilityNodeInfo again = findOffButton();
                if (again != null) offBtn = again;
            }
        }
        if (offBtn == null || !offBtn.isVisibleToUser() || !offBtn.isEnabled() || stopRequested)
            return Result.fail("오른쪽 위 전원 버튼을 찾지 못함");
        if (!offBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK) && !clickNode(offBtn)) {
            return Result.fail("전원 버튼을 누르지 못함");
        }
        confirmDialogIfAny();
        // '끄는 중'이나 '전원을 켜 주세요'로 바뀌면 바로 다음 기기로
        AccessibilityNodeInfo done =
                waitFor(
                        () -> {
                            AccessibilityNodeInfo a = visibleText("전원을 켜 주세요");
                            if (a == null) a = visibleText("전원을 켜주세요");
                            if (a == null) a = textContaining("끄는 중");
                            return a;
                        },
                        pick(6500, 5500, 4500));
        if (done != null) return Result.ok("꺼짐 또는 종료 진행 확인");
        return Result.fail("전원 버튼 누름 (꺼짐 확인 안 됨)").noRetry();
    }

    private static final String ID_MODES_BTN = "kr.co.ceragem.iot:id/open_body_parts_modes";
    private static final String ID_SPINE_MODES_BTN =
            "kr.co.ceragem.iot:id/open_body_parts_spine_modes";
    private static final String ID_SHEET_DONE = "kr.co.ceragem.iot:id/do_positive";
    private static final String ID_SHEET_ITEM_TITLE = "kr.co.ceragem.iot:id/item_widget_03";

    private static String modeText(CharSequence raw) {
        if (raw == null) return "";
        return norm(java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC))
                .replaceAll("[\\p{Z}\\p{Cf}]", "");
    }

    // 번호가 생략된 제목은 이름으로 찾는다. 명시된 번호가 다르면 선택하지 않는다.
    private static int modeRank(CharSequence raw, String no, String name) {
        String want = modeText(name).replaceFirst("모드$", "");
        if (want.isEmpty()) return 0;
        String text = modeText(raw).replaceFirst("^(?:\\[[^0-9\\]]+\\])+", "");
        java.util.regex.Matcher number = java.util.regex.Pattern
                .compile("^(?:\\(([0-9]+)\\)|\\[([0-9]+)\\]|([0-9]+))(?:번)?[.):·-]?")
                .matcher(text);
        int rank = 1;
        if (number.find()) {
            String id = number.group(1) != null ? number.group(1)
                    : number.group(2) != null ? number.group(2) : number.group(3);
            String expected = modeText(no).replaceFirst("^0+", "");
            if (!expected.isEmpty() && !expected.equals(id.replaceFirst("^0+", ""))) return 0;
            if (!expected.isEmpty()) rank = 2;
            text = text.substring(number.end());
        }
        return text.equals(want) || text.equals(want + "모드") ? rank : 0;
    }

    private AccessibilityNodeInfo spineList() {
        AccessibilityNodeInfo list = findById("kr.co.ceragem.iot:id/master_v_body_parts_spine_auto_modes");
        if (list == null || !list.isVisibleToUser())
            list = findById("kr.co.ceragem.iot:id/master_v_body_parts_spine_modes");
        return list != null && list.isVisibleToUser() ? list : null;
    }

    private AccessibilityNodeInfo findSheetItem(String no, String name) {
        AccessibilityNodeInfo list = spineList();
        if (list == null) return null;
        AccessibilityNodeInfo best = null;
        int highest = 0;
        for (AccessibilityNodeInfo item : allNodes(list)) {
            if (!item.isVisibleToUser() || !item.isEnabled()) continue;
            boolean title = ID_SHEET_ITEM_TITLE.equals(item.getViewIdResourceName());
            CharSequence label = item.getText();
            if (modeText(label).isEmpty()) label = item.getContentDescription();
            int rank = modeRank(label, no, name);
            if (rank == 0) continue;
            rank = 2 * rank + (title ? 1 : 0);
            if (rank > highest) {
                highest = rank;
                best = item;
            } else if (rank == highest) {
                best = null;
            }
        }
        return best;
    }

    private AccessibilityNodeInfo searchSpineItem(String no, String name) {
        AccessibilityNodeInfo item = waitFor(() -> findSheetItem(no, name), 1800);
        if (item != null) return item;
        for (int action : new int[] {AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD}) {
            for (int i = 0; i < 8 && !stopRequested; i++) {
                AccessibilityNodeInfo list = spineList();
                if (list == null || !list.isScrollable() || !list.performAction(action)) break;
                sleep(pick(600, 450, 350));
                item = findSheetItem(no, name);
                if (item != null) return item;
            }
        }
        return waitFor(() -> findSheetItem(no, name), 1200);
    }

    private AccessibilityNodeInfo visibleDesc(String desc) {
        AccessibilityNodeInfo root = targetRoot();
        if (root == null) return null;
        String want = norm(desc);
        for (AccessibilityNodeInfo n : allNodes(root)) {
            if (n.isVisibleToUser() && norm(n.getContentDescription()).equals(want)) return n;
        }
        return null;
    }

    /** 척추(첫 번째) 페이지의 모드를 설정한 모드(기본: 릴렉스 모드)로 바꾼다. ▶는 누르지 않는다. */
    private Result changeSpineMode(Config c) {
        final String target =
                c.changeModeName == null || c.changeModeName.trim().isEmpty()
                        ? "릴렉스 모드"
                        : c.changeModeName.trim();
        final String shortName = target.replace("모드", "").trim(); // "릴렉스"
        sleep(pick(1200, 800, 500));
        showModePages();

        // 모드 넘기기 화면을 맨 앞(척추 페이지)으로, 이름이 자리 잡을 때까지 확인
        goToFirstPage();
        final String no = c.changeModeNo == null ? "" : c.changeModeNo.trim();

        // 아래쪽 '모드' 버튼 (숫자가 현재 모드 번호, 릴렉스 = 2)
        AccessibilityNodeInfo btn = findCenteredOrVisible(ID_MODES_BTN);
        if (btn == null) btn = findCenteredOrVisible(ID_SPINE_MODES_BTN);
        if (btn == null) return Result.fail("모드 버튼을 찾지 못함");
        if ((!no.isEmpty() && no.equals(norm(btn.getText()))) || isModeCentered(target)) {
            String spMsg = applySpeed(c);
            if (spMsg.contains("실패") || spMsg.contains("못")) return Result.fail(spMsg).noRetry();
            String base = "이미 " + target + (no.isEmpty() ? "" : " (모드 " + no + ")");
            return spMsg.startsWith("속도 ") && !spMsg.contains("이미") && !spMsg.contains("못")
                    ? Result.ok(base + " / " + spMsg)
                    : Result.skip(base + (spMsg.isEmpty() ? "" : " / " + spMsg));
        }
        Result error = openSpineSheet(btn);
        if (error != null) return error;
        error = pickSpineItem(no, shortName);
        if (error != null) return error;
        return confirmSpineMode(c, target, no, shortName);
    }

    private Result openSpineSheet(AccessibilityNodeInfo btn) {
        if (stopRequested || !btn.isEnabled()) return Result.fail("모드 선택 중단").noRetry();
        if (!btn.performAction(AccessibilityNodeInfo.ACTION_CLICK) && !clickNode(btn)) {
            return Result.fail("모드 버튼을 누르지 못함");
        }

        // 모드 선택 창(아래에서 올라오는 시트)이 뜰 때까지
        AccessibilityNodeInfo sheet =
                waitFor(
                        () -> {
                            AccessibilityNodeInfo n = findById(ID_SHEET_DONE);
                            return n != null ? n : findById(ID_SHEET_ITEM_TITLE);
                        },
                        4000);
        if (sheet == null) {
            log("모드 선택 창이 뜨지 않음");
            snapshot("모드 버튼 누른 뒤");
            return Result.fail("모드 선택 창이 열리지 않음");
        }
        sleep(pick(500, 300, 200));
        // 척추 모드 창이 맞는지(음파 진동 페이지의 모드 창이면 잘못 바꾸지 않도록 닫는다)
        if (findById("kr.co.ceragem.iot:id/master_v_body_parts_spine_modes") == null
                && findById("kr.co.ceragem.iot:id/master_v_body_parts_spine_auto_modes") == null) {
            log("열린 창이 척추 모드 창이 아님 — 닫고 중단");
            snapshot("척추 모드 창 아님");
            if (!stopRequested && targetRoot() != null) performGlobalAction(GLOBAL_ACTION_BACK);
            return Result.fail("척추 모드 창이 아님 (첫 페이지로 못 감)");
        }

        // '자동 모드' 탭이 선택돼 있지 않으면 누른다(선택된 탭은 누를 수 없는 상태로 나옴)
        AccessibilityNodeInfo autoTab = visibleDesc("자동 모드");
        if (!stopRequested && autoTab != null && autoTab.isEnabled() && autoTab.isClickable()) {
            autoTab.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            sleep(pick(800, 500, 350));
        }
        return null;
    }

    private Result pickSpineItem(String no, String shortName) {
        AccessibilityNodeInfo item = searchSpineItem(no, shortName);
        if (item == null) {
            log("모드 목록에서 '" + no + "." + shortName + "' 항목을 찾지 못함");
            snapshot("모드 선택 창");
            if (!stopRequested && targetRoot() != null) performGlobalAction(GLOBAL_ACTION_BACK);
            return Result.fail("모드 목록에서 '" + shortName + "'을 찾지 못함");
        }
        if (stopRequested || !item.refresh() || !item.equals(findSheetItem(no, shortName)))
            return Result.fail("모드 선택 직전 목록 변경 — 누르지 않음").noRetry();
        log("모드 항목 선택: " + item.getText());
        // 줄 전체(누를 수 있는 부모)를 누른다. 오른쪽 ＋ 버튼은 누르지 않는다.
        AccessibilityNodeInfo list = spineList();
        AccessibilityNodeInfo row = item;
        boolean picked = false;
        for (int depth = 0; depth < 5 && list != null && row != null && !row.equals(list); depth++) {
            if (stopRequested || !row.isVisibleToUser() || !row.isEnabled() || row.isScrollable()) break;
            if (row.isClickable()) {
                picked = row.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                break;
            }
            row = row.getParent();
        }
        if (!picked) return Result.fail("모드 항목을 누르지 못함");
        sleep(pick(700, 450, 300));
        return null;
    }

    private Result confirmSpineMode(Config c, String target, String no, String shortName) {
        AccessibilityNodeInfo doneBtn = findById(ID_SHEET_DONE);
        if (doneBtn == null) doneBtn = visibleTextContaining("완료");
        if (stopRequested) return Result.fail("중지됨").noRetry();
        if (doneBtn != null && doneBtn.isEnabled() && doneBtn.isVisibleToUser()) {
            if (!doneBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) clickNode(doneBtn);
        } else {
            log("완료 버튼을 찾지 못함");
        }
        sleep(pick(800, 500, 300));
        AccessibilityNodeInfo done =
                waitFor(
                        () -> {
                            if (spineList() != null) return null;
                            if (isModeCentered(target) || isModeCentered(shortName)) return targetRoot();
                            AccessibilityNodeInfo b = findCenteredOrVisible(ID_MODES_BTN);
                            if (b == null) b = findCenteredOrVisible(ID_SPINE_MODES_BTN);
                            return (b != null && !no.isEmpty() && no.equals(norm(b.getText())))
                                    ? b
                                    : null;
                        },
                        4000);
        if (done != null) {
            // 모드를 바꾸면 속도가 '정속'으로 돌아가므로, 설정한 속도로 다시 맞춘다
            String spMsg = applySpeed(c);
            if (spMsg.contains("실패") || spMsg.contains("못")) return Result.fail(spMsg).noRetry();
            return Result.ok(target + "로 변경" + (spMsg.isEmpty() ? "" : " / " + spMsg));
        }
        issues++;
        log("모드를 골랐지만 모드 번호가 " + no + "로 바뀐 것을 확인하지 못함");
        snapshot("모드 변경 확인 실패");
        return Result.fail(shortName + " 선택함 — 변경 확인 안 됨").noRetry();
    }

    // ---------------------------------------------------------------- 온열 (온도 창)
    // 점검은 이 창을 열지 않는다. 온열 버튼(끄기·기본·높게·복부만 높게)을 눌렀을 때만 연다.

    private static final String ID_TEMP_BTN = "kr.co.ceragem.iot:id/open_body_parts_temperatures";
    private static final String ID_TEMP_LIST = "kr.co.ceragem.iot:id/master_v_temperatures";
    private static final String ID_TEMP_BATCH = "kr.co.ceragem.iot:id/do_batch_temperature";
    private static final String ID_TEMP_DEC = "kr.co.ceragem.iot:id/do_decrease";
    private static final String ID_TEMP_INC = "kr.co.ceragem.iot:id/do_increase";
    private static final String ID_TEMP_TEXT = "kr.co.ceragem.iot:id/dialog_widget_05";

    /** 모드별 목표 온도(위→아래 4칸). -1 = 그 칸은 건드리지 않음. */
    private static int[] heatTargets(int mode) {
        switch (mode) {
            case MODE_HEAT_OFF:
                return new int[] {0, 0, 0, 0};
            case MODE_HEAT_BASE:
                return new int[] {44, 44, 44, 37};
            case MODE_HEAT_HIGH:
                return new int[] {50, 50, 50, 50};
            default:
                return new int[] {-1, -1, -1, 50}; // 복부만 높게
        }
    }

    /** 0·50은 '일괄 온도 설정'을 켜고 한 칸만 맞추면 전부 따라온다. 기본·복부만은 칸마다 따로. */
    private static boolean heatUsesBatch(int mode) {
        return mode == MODE_HEAT_OFF || mode == MODE_HEAT_HIGH;
    }

    private static String heatStr(int[] v) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length; i++) {
            if (i > 0) sb.append('·');
            sb.append(v[i] < 0 ? "?" : String.valueOf(v[i]));
        }
        return sb.toString();
    }

    /** 온도 창의 칸들(위→아래). 줄이기/늘리기 버튼이 보이는 줄만. */
    private List<AccessibilityNodeInfo> heatRows() {
        List<AccessibilityNodeInfo> rows = new ArrayList<>();
        AccessibilityNodeInfo root = targetRoot();
        if (root == null) return rows;
        List<AccessibilityNodeInfo> lists = root.findAccessibilityNodeInfosByViewId(ID_TEMP_LIST);
        if (lists == null || lists.size() != 1 || !lists.get(0).isVisibleToUser()) return rows;
        AccessibilityNodeInfo list = lists.get(0);
        for (int i = 0; i < list.getChildCount(); i++) {
            AccessibilityNodeInfo ch = list.getChild(i);
            if (ch == null) continue;
            List<AccessibilityNodeInfo> inc = ch.findAccessibilityNodeInfosByViewId(ID_TEMP_INC);
            if (inc == null || inc.isEmpty() || !inc.get(0).isVisibleToUser()) continue;
            rows.add(ch);
        }
        java.util.Collections.sort(
                rows,
                (a, b) -> {
                    Rect ra = new Rect(), rb = new Rect();
                    a.getBoundsInScreen(ra);
                    b.getBoundsInScreen(rb);
                    return Integer.compare(ra.top, rb.top);
                });
        return rows;
    }

    /** "OFF"·"꺼짐"이면 0, 숫자면 그 값, 읽을 수 없으면 -1. */
    private static int heatToken(String raw) {
        if (raw == null) return -1;
        String t = raw.trim();
        if ("OFF".equalsIgnoreCase(t) || "꺼짐".equals(t)) return 0;
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("([0-9]{1,2})\\s*(?:℃|°[Cc]?)?").matcher(t);
        if (!m.matches()) return -1;
        int value = Integer.parseInt(m.group(1));
        return value <= 50 ? value : -1;
    }

    private static final String HEAT_BAR = "kr.co.ceragem.iot:id/seek_master_v_temperature";
    private String heatDiagnostic = "";
    private int heatStartAlerts;

    // 한 행의 직계 자식만 사용한다. 창 머리에도 같은 ID가 있다.
    private AccessibilityNodeInfo heatChild(AccessibilityNodeInfo parent, String id) {
        AccessibilityNodeInfo match = null;
        for (int i = 0; i < parent.getChildCount(); i++) {
            AccessibilityNodeInfo n = parent.getChild(i);
            if (n == null || !n.isVisibleToUser() || !id.equals(n.getViewIdResourceName())) continue;
            if (match != null) return null;
            match = n;
        }
        return match;
    }

    private int sliderSetting(AccessibilityNodeInfo bar, boolean refresh) {
        if (bar == null) return -1;
        if (refresh && (!bar.refresh() || !bar.isVisibleToUser()
                || !HEAT_BAR.equals(bar.getViewIdResourceName()))) return -1;
        int found = -1;
        for (int i = -1; i < bar.getChildCount(); i++) {
            AccessibilityNodeInfo n = i < 0 ? bar : bar.getChild(i);
            if (refresh && i >= 0 && (n == null || !n.refresh())) return -1;
            if (n == null || !n.isVisibleToUser() || n.getContentDescription() == null) continue;
            String label = n.getContentDescription().toString().trim();
            if (!label.startsWith("Value,")) continue;
            int value = heatToken(label.substring(6));
            if (value < 0 || (found >= 0 && value != found)) return -1;
            found = value;
        }
        return found;
    }

    private boolean confirmHeatText(AccessibilityNodeInfo field, int shown) {
        if (field == null || !field.refresh() || !field.isVisibleToUser()
                || !ID_TEMP_TEXT.equals(field.getViewIdResourceName())) return false;
        CharSequence raw = field.getText();
        if (raw == null) return false;
        String text = raw.toString().replace('\u00a0',' ').replace('\u202f',' ').trim();
        int slash = text.indexOf('/');
        return slash == text.lastIndexOf('/') && heatToken(text.substring(slash + 1)) == shown;
    }

    private int heatValue(AccessibilityNodeInfo row, int idx) {
        AccessibilityNodeInfo field = heatChild(row, ID_TEMP_TEXT);
        CharSequence raw = field == null ? null : field.getText();
        String text = raw == null ? "" : raw.toString().replace('\u00a0',' ').replace('\u202f',' ').trim();
        int slash = text.indexOf('/');
        if (slash != text.lastIndexOf('/')) {
            heatDiagnostic = (idx + 1) + "칸 온도 구분자 중복";
            return -1;
        }
        int shown = heatToken(text.substring(slash + 1));
        AccessibilityNodeInfo bar = heatChild(row, HEAT_BAR);
        // 표시값을 먼저 읽고, 갱신 중인 슬라이더가 같은 설정을 가리키는지 검증한다.
        if (shown < 0) {
            heatDiagnostic = (idx + 1) + "칸 설정 온도 표시 판독 실패";
            return -1;
        }
        int slider = sliderSetting(bar, false);
        if (slider >= 0 && shown != slider) {
            // 갱신값은 해당 노드에만 반영될 수 있으므로 같은 행의 새 표시와 즉시 대조한다.
            int refreshed = sliderSetting(bar, true);
            boolean confirmed = refreshed == shown && confirmHeatText(field, shown);
            log("온열 " + (idx + 1) + "칸 설정=" + shown + " 슬라이더=" + slider
                    + " 새로 읽음=" + refreshed + (confirmed ? " · 갱신 일치" : " · 재확인 대기"));
            if (confirmed) return shown;
            heatDiagnostic = (idx + 1) + "칸 설정=" + shown + ", 기존 슬라이더=" + slider
                    + ", 갱신=" + refreshed + ", 표시 재확인 실패";
            return -1;
        }
        if (shown == slider) return shown;
        heatDiagnostic = (idx + 1) + "칸 표시=" + text.replaceAll("[^0-9 /℃°COF꺼짐.]", "?")
                + ", 설정=" + shown + ", 슬라이더=" + slider;
        log("온열 판독 " + heatDiagnostic);
        return -1;
    }

    private int[] heatReadAll() {
        return heatReadAll(5);
    }

    private int[] heatReadAll(int attempts) {
        int[] values = new int[0];
        for (int attempt = 0; attempt < attempts && !stopRequested; attempt++) {
            if (attempt > 0) sleep(250);
            List<AccessibilityNodeInfo> rows = heatRows();
            values = new int[rows.size()];
            boolean valid = rows.size() == 4;
            if (!valid) heatDiagnostic = "표시 행 " + rows.size();
            for (int i = 0; i < values.length; i++) {
                values[i] = heatValue(rows.get(i), i);
                if (values[i] < 0) valid = false;
            }
            if (valid) {
                heatDiagnostic = "";
                return values;
            }
        }
        return values;
    }

    // 일괄 조절 중에도 다른 행이 사라지거나 두 판독값이 어긋나면 추가 입력을 막는다.
    private int checkedRow(List<AccessibilityNodeInfo> rows, int idx, int[] expected) {
        if (rows.size() != 4 || idx < 0 || idx >= 4) {
            heatDiagnostic = "표시 행 " + rows.size();
            return -1;
        }
        int current = -1;
        for (int i = 0; i < 4; i++) {
            int value = heatValue(rows.get(i), i);
            if (value < 0) return -1;
            if (i == idx) current = value;
            else if (expected != null && value != expected[i]) {
                heatDiagnostic = (i + 1) + "칸 동시 변경 " + expected[i] + " → " + value;
                return -1;
            }
        }
        heatDiagnostic = "";
        return current;
    }

    private int heatAt(int idx, int[] expected) {
        for (int attempt = 0; attempt < 11 && !stopRequested; attempt++) {
            if (attempt > 0) sleep(150);
            if (stopRequested) return -1;
            int value = checkedRow(heatRows(), idx, expected);
            if (value >= 0) return value;
        }
        return -1;
    }

    /** 값이 before에서 바뀔 때까지 최대 ms 기다린다. 마지막으로 읽은 값. */
    private int heatWaitChange(int idx, int before, long ms, int[] expected) {
        long end = android.os.SystemClock.elapsedRealtime() + ms;
        int v = heatAt(idx, expected);
        while (v == before && android.os.SystemClock.elapsedRealtime() < end && !stopRequested) {
            sleep(speed >= 2 ? 100 : 200);
            v = heatAt(idx, expected);
        }
        return v;
    }

    /** 줄이기/늘리기 버튼 한 번. 버튼이 없거나 눌리지 않는 상태(한계)면 false. */
    private boolean heatPress(int idx, boolean up, boolean batch, int before, int[] expected) {
        List<AccessibilityNodeInfo> rows = heatRows();
        if (checkedRow(rows, idx, expected) != before) return false;
        List<AccessibilityNodeInfo> bs =
                rows.get(idx).findAccessibilityNodeInfosByViewId(up ? ID_TEMP_INC : ID_TEMP_DEC);
        if (bs == null || bs.size() != 1 || !batchMatches(batch)) return false;
        AccessibilityNodeInfo b = bs.get(0);
        return b.isEnabled()
                && b.isVisibleToUser()
                && !stopRequested
                && b.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    // 접근성 범위가 실제 설정 온도와 일치하는 조절기만 사용한다.
    private boolean supportsTemperature(AccessibilityNodeInfo node, int current, int target) {
        if (node == null || !node.isVisibleToUser() || !node.isEnabled()
                || !node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS))
            return false;
        AccessibilityNodeInfo.RangeInfo range = node.getRangeInfo();
        return range != null && range.getCurrent() == current
                && range.getMin() >= 0 && range.getMax() <= 50
                && range.getMin() <= current && current <= range.getMax()
                && range.getMin() <= target && target <= range.getMax();
    }

    private int tryTemperatureSlider(int idx, int target, boolean batch, int before, int[] expected) {
        List<AccessibilityNodeInfo> rows = heatRows();
        if (checkedRow(rows, idx, expected) != before || !batchMatches(batch)) return -1;
        AccessibilityNodeInfo bar = heatChild(rows.get(idx), HEAT_BAR);
        if (bar == null) return -1;
        AccessibilityNodeInfo control = bar.getChildCount() == 1 ? bar.getChild(0) : null;
        if (!supportsTemperature(control, before, target)) {
            if (!supportsTemperature(bar, before, target)) {
                log("온열 " + (idx + 1) + "칸 직접 설정 미지원 또는 범위 불일치");
                return before;
            }
            control = bar;
        }
        android.os.Bundle args = new android.os.Bundle();
        args.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, target);
        if (stopRequested || targetRoot() == null || !batchMatches(batch)) return -1;
        if (!control.refresh() || !supportsTemperature(control, before, target)) {
            // 직접 요청 전 조절기가 교체됐다. 네 칸과 일괄 상태가 그대로일 때만 버튼으로 전환.
            return heatAt(idx, expected) == before && batchMatches(batch) ? before : -1;
        }
        if (!batchMatches(batch) || stopRequested) return -1;
        boolean sent = control.performAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), args);
        log("온열 " + (idx + 1) + "칸 직접 설정 " + before + " → " + target + " 요청=" + sent);
        return settledTemperature(idx, target, batch, before, expected);
    }

    // 요청 반환값과 화면 반영 시점이 다를 수 있다. 목표 도달은 2회 확인하고,
    // 부분 반영 또는 미반영은 관찰 시간이 끝난 뒤 안정된 값에서만 버튼으로 이어 간다.
    private int settledTemperature(int idx, int target, boolean batch, int before, int[] expected) {
        final long observeMs = 4000;
        long start = heatNow();
        long stableSince = start;
        int last = before;
        while (!stopRequested && heatNow() - start < observeMs + 500) {
            int value = heatAt(idx, expected);
            if (value < 0 || stopRequested || !batchMatches(batch)) return -1;
            if (target > before ? value < last || value > target : value > last || value < target) {
                heatDiagnostic = (idx + 1) + "칸 직접 설정 방향 또는 범위 이상 " + last + " → " + value;
                return -1;
            }
            long now = heatNow();
            if (now - start >= observeMs + 500) break;
            if (value != last) {
                last = value;
                stableSince = now;
            } else if (value == target ? now - stableSince >= 250
                    : now - start >= observeMs && now - stableSince >= 750) {
                log("온열 " + (idx + 1) + "칸 직접 설정 확인=" + value + " 경과=" + (now - start) + "ms");
                return value;
            }
            sleep(value == target ? 250 : 150);
        }
        heatDiagnostic = (idx + 1) + "칸 직접 설정 갱신 미확정";
        return -1;
    }

    private boolean heatDrive(int idx, int target, boolean batch, int[] expected) {
        int cur = heatAt(idx, expected);
        if (cur < 0 || (expected != null && cur != expected[idx])) return false;
        if (Math.abs(cur - target) > 2 && !stopRequested) {
            cur = tryTemperatureSlider(idx, target, batch, cur, expected);
            if (cur < 0 || stopRequested) return false;
            if (cur != target) log("온열 " + (idx + 1) + "칸 버튼 조절 시작 " + cur + " → " + target);
        }
        for (int i = 0; i < 51 && cur >= 0 && !stopRequested; i++) {
            if (cur == target) return true;
            if (!heatPress(idx, target > cur, batch, cur, expected)) return false;
            int next = heatWaitChange(idx, cur, pick(1800, 1500, 1200), expected);
            if (next < 0
                    || next == cur
                    || (target > cur ? next < cur || next > target : next > cur || next < target))
                return false;
            log("온열 " + (idx + 1) + "칸 설정·슬라이더 일치 " + cur + " → " + next + " 목표 " + target);
            cur = next;
        }
        return false;
    }

    private boolean batchMatches(boolean want) {
        AccessibilityNodeInfo cb = findById(ID_TEMP_BATCH);
        return heatStartAlerts == netAlerts && cb != null && cb.isVisibleToUser()
                && cb.isCheckable() && cb.isChecked() == want;
    }

    private boolean heatSetBatch(boolean want) {
        AccessibilityNodeInfo cb = findById(ID_TEMP_BATCH);
        if (cb == null) {
            log("일괄 온도 설정 체크를 찾지 못함");
            return false;
        }
        if (!cb.isCheckable()) {
            log("일괄 온도 설정: 체크 상태를 읽을 수 없음");
            return false;
        }
        log(
                "일괄 온도 설정: 지금 "
                        + (cb.isChecked() ? "켜짐" : "꺼짐")
                        + " → "
                        + (want ? "켜기" : "끄기")
                        + " 필요: "
                        + (cb.isChecked() != want));
        if (cb.isChecked() == want) return true;
        if (!cb.isEnabled()
                || !cb.isVisibleToUser()
                || stopRequested
                || !cb.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return false;
        sleep(pick(500, 350, 250));
        AccessibilityNodeInfo again =
                waitFor(
                        () -> {
                            AccessibilityNodeInfo n = findById(ID_TEMP_BATCH);
                            return n != null
                                            && n.isVisibleToUser()
                                            && n.isCheckable()
                                            && n.isChecked() == want
                                    ? n
                                    : null;
                        },
                        1500);
        if (again == null) log("일괄 온도 설정을 눌렀지만 바뀐 것을 확인하지 못함");
        return again != null;
    }

    /** 온도 창을 연 채 실패했을 때: 완료는 누르지 않고 닫는다. */
    private boolean closeHeatSheet() {
        if (!stopRequested && findById(ID_TEMP_LIST) == null) return heatDetail() != null;
        if (stopRequested || targetRoot() == null
                || findById(ID_TEMP_LIST) == null
                || !performGlobalAction(GLOBAL_ACTION_BACK)) return false;
        return heatDetail() != null;
    }

    private AccessibilityNodeInfo heatDetail() {
        return waitFor(
                () -> findById(ID_TEMP_LIST) == null ? findCenteredOrVisible(ID_TEMP_BTN) : null,
                4000);
    }

    private boolean openHeatSheet() {
        AccessibilityNodeInfo btn = findCenteredOrVisible(ID_TEMP_BTN);
        if (btn == null
                || !btn.isEnabled()
                || !btn.isVisibleToUser()
                || stopRequested
                || !btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return false;
        return waitFor(() -> heatRows().size() == 4 ? targetRoot() : null, 5000) != null;
    }

    private Result heatFailure(String why) {
        if (!heatDiagnostic.isEmpty()) why += " (" + heatDiagnostic + ")";
        if (!stopRequested && findById(ID_TEMP_LIST) != null) {
            log("온열 실패 화면 " + why);
            for (AccessibilityNodeInfo row : heatRows()) {
                StringBuilder ids = new StringBuilder();
                for (int i = 0; i < row.getChildCount(); i++) {
                    AccessibilityNodeInfo n = row.getChild(i);
                    if (n != null) ids.append(n.getViewIdResourceName()).append(' ');
                }
                log("온열 행 구조 " + ids);
            }
            closeHeatSheet();
        }
        return Result.fail(why + " — 기기 직접 확인").noRetry();
    }

    private Result setHeat(String name, int mode) {
        heatDiagnostic = "";
        int alerts = netAlerts;
        heatStartAlerts = alerts;
        if (stopRequested || !isHeatMode(mode)) return Result.fail("온열 중단");
        sleep(pick(1200, 800, 500));
        if (stopRequested) return Result.fail("중지됨");
        showModePages();
        if (!stopRequested && findCenteredOrVisible(ID_TEMP_BTN) == null) goToFirstPage();
        if (stopRequested || alerts != netAlerts) return Result.fail("온열 진입 중단").noRetry();
        if (!heatDeviceMatches(name) || alerts != netAlerts)
            return Result.fail("온열 진입 전 기기 또는 통신 상태 변경").noRetry();
        if (!openHeatSheet()) return heatFailure("온도 창 4칸 확인 실패");
        sleep(pick(600, 400, 250));
        final int[] before = heatReadAll();
        if (before.length != 4 || alerts != netAlerts) return heatFailure("온도 창 또는 통신 이상");
        int[] want = heatTargets(mode);
        for (int i = 0; i < 4; i++) {
            if (before[i] < 0) return heatFailure("설정 온도 판독 실패");
            if (want[i] < 0) want[i] = before[i];
        }
        log("온열 " + heatStr(before) + " → " + heatStr(want));
        if (java.util.Arrays.equals(before, want)) {
            sleep(pick(500, 350, 250));
            if (stopRequested || !java.util.Arrays.equals(heatReadAll(), want) || alerts != netAlerts)
                return heatFailure("기존 설정 재확인 실패");
            return closeHeatSheet() && alerts == netAlerts && !stopRequested
                    ? Result.skip("이미 설정됨 " + heatStr(want))
                    : Result.fail("온도 창 닫힘 확인 실패");
        }
        return adjustHeat(name, mode, alerts, before, want);
    }

    private Result adjustHeat(String name, int mode, int alerts, int[] before, int[] want) {
        boolean batch = heatUsesBatch(mode);
        if (stopRequested || !heatSetBatch(batch) || !batchMatches(batch) || alerts != netAlerts)
            return heatFailure("일괄 설정 확인 실패");
        // 개별 조절에서는 선택한 행 이외의 설정이 유지돼야 한다.
        int[] expected = batch ? null : before.clone();
        for (int i = 3; i >= 0; i--) {
            if (mode == MODE_HEAT_ABD && i != 3) continue;
            if (batch && before[i] == want[i]) continue;
            if (!heatDrive(i, want[i], batch, expected)) return heatFailure((i + 1) + "번째 온도 조절 실패");
            if (expected != null) expected[i] = want[i];
            if (batch && java.util.Arrays.equals(want, heatReadAll())) break;
        }
        return commitHeat(name, mode, alerts, batch, before, want);
    }

    private Result commitHeat(String name, int mode, int alerts, boolean batch, int[] before, int[] want) {
        sleep(pick(500, 350, 250));
        if (!java.util.Arrays.equals(want, heatReadAll()))
            return heatFailure("완료 직전 온도 불일치");
        AccessibilityNodeInfo done = findById(ID_SHEET_DONE);
        if (done == null
                || !done.isVisibleToUser()
                || !done.isEnabled()
                || !batchMatches(batch)
                || alerts != netAlerts
                || stopRequested
                || !done.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            return heatFailure("목표 온도 또는 완료 동작 확인 실패");
        if (heatDetail() == null || alerts != netAlerts || stopRequested)
            return Result.fail("완료 후 복귀 확인 실패 — 기기 직접 확인");
        return confirmHeat(name, mode, alerts, before, want);
    }

    // 완료는 재입력하지 않는다. 같은 기기의 상세 화면만 다시 연다.
    private boolean reopenHeatDevice(String name, int alerts) {
        if (!closeHeatSheet() || stopRequested || netAlerts != alerts) return false;
        Config c = Config.load(this);
        if (!returnToList(c) || stopRequested || netAlerts != alerts) return false;
        return openHeatReadOnly(c, name, alerts, false);
    }

    private boolean openHeatReadOnly(Config c, String name, int alerts, boolean fresh) {
        if (stopRequested || (fresh && !launchTarget())) return false;
        AccessibilityNodeInfo card = findCard(c, name, fresh);
        if (card == null || stopRequested || netAlerts != alerts) return false;
        String status = collectText(card);
        if (isNetDown(status) || status.contains("전원 꺼짐")) return false;
        return openDevice(c, name, card) == null && heatDeviceMatches(name)
                && !stopRequested && netAlerts == alerts && openHeatSheet();
    }

    private long heatNow() {
        return android.os.SystemClock.elapsedRealtime();
    }

    private Result confirmHeat(String name, int mode, int alerts, int[] before, int[] want) {
        sleep(pick(900, 700, 500));
        if (stopRequested || !heatDeviceMatches(name) || alerts != netAlerts || !openHeatSheet())
            return heatFailure("저장 확인 불가 — 대상 또는 온도 창 확인 실패");
        return verifyHeat(name, mode, alerts, new int[][] {before, want, null}, false);
    }

    private Result finalHeatCheck(String name, int mode, Result prior, boolean fresh) {
        int alerts = netAlerts;
        if (!openHeatReadOnly(Config.load(this), name, alerts, fresh)) {
            return Result.fail(prior.msg + " · 마지막 조회 불가").noRetry();
        }
        return verifyHeat(name, mode, alerts, prior.heatPending, true);
    }

    private String heatAudit(int[][] data, int[] saved) {
        List<Integer> different = new ArrayList<>();
        for (int i = 0; i < 4; i++)
            if (saved.length != 4 || saved[i] != data[1][i]) different.add(i + 1);
        String audit = "최초=" + heatStr(data[0]) + " 목표=" + heatStr(data[1])
                + " 저장직후=" + heatStr(data[2]) + " 최종=" + heatStr(saved)
                + " 불일치칸=" + different;
        log("온열 검증 " + audit);
        return audit;
    }

    private Result verifiedHeat(int mode, int alerts, boolean delayed, boolean last, String audit) {
        boolean closed = closeHeatSheet();
        if (stopRequested || alerts != netAlerts) return Result.fail("저장 확인 중단 " + audit).noRetry();
        String status = last ? " 마지막 조회 확인 " : delayed ? " 갱신 지연 후 확인 " : " 앱 설정 재확인 ";
        Result r = Result.ok(modeLabel(mode) + status + (closed ? "" : "⚠ 화면 복귀 미확인 ") + audit);
        r.returnWarning = !closed;
        return r;
    }

    private Result verifyHeat(String name, int mode, int alerts, int[][] data, boolean last) {
        long end = heatNow() + (last ? 2000 : 5000);
        boolean reopened = false, delayed = false;
        int matches = 0, misses = 0, old = 0;
        int[] saved = new int[0];
        while (!stopRequested && alerts == netAlerts && heatNow() < end) {
            long delay = matches > 0 ? pick(850, 650, 500) : 350;
            if (end - heatNow() < delay) break;
            sleep(delay);
            if (stopRequested || alerts != netAlerts || heatNow() > end) break;
            saved = heatReadAll(1);
            if (data[2] == null) data[2] = saved.clone();
            if (stopRequested || alerts != netAlerts || heatNow() > end) break;
            log("온열 저장 확인 목표=" + heatStr(data[1]) + " 조회=" + heatStr(saved));
            if (java.util.Arrays.equals(data[1], saved)) {
                if (++matches >= 2)
                    return verifiedHeat(mode, alerts, delayed, last, heatAudit(data, saved));
                old = misses = 0;
                continue;
            }
            matches = 0;
            delayed = true;
            old = java.util.Arrays.equals(data[0], saved) ? old + 1 : 0;
            if (!last && !reopened && ++misses >= 3) {
                long remaining = end - heatNow() + 5000;
                log("온열 미일치 — 같은 기기 재조회 (저장 재입력 없음)");
                if (!reopenHeatDevice(name, alerts)) break;
                end = heatNow() + remaining;
                reopened = true;
                old = 0;
            }
        }
        if (data[2] == null) data[2] = new int[0];
        String audit = heatAudit(data, saved);
        if (stopRequested || alerts != netAlerts) return heatFailure("저장 확인 불가 — 중지 또는 통신 이상 " + audit);
        String why = (last || reopened) && old >= 2 ? "저장 미반영 의심" : "저장 확인 불가";
        Result result = heatFailure(why + " " + audit);
        if (!last) result.heatPending = data;
        return result;
    }

    private static final String ID_SPEED_BTN = "kr.co.ceragem.iot:id/open_spine_mode_speeds";

    /** 속도 버튼 → 저속/정속/고속 고르고 ✓ 완료. 설정이 비어 있으면 아무것도 안 함. */
    private String applySpeed(Config c) {
        String sp =
                !speedOverride.isEmpty()
                        ? speedOverride
                        : (c.changeSpeed == null ? "" : c.changeSpeed.trim());
        int idx = sp.contains("저") ? 0 : sp.contains("정") ? 1 : sp.contains("고") ? 2 : -1;
        return idx < 0 ? "" : quickSpeed(idx);
    }

    private AccessibilityNodeInfo findCenteredOrVisible(String id) {
        AccessibilityNodeInfo n = findCenteredById(id);
        if (n != null) return n;
        AccessibilityNodeInfo root = targetRoot();
        if (root == null) return null;
        List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByViewId(id);
        if (found == null) return null;
        for (AccessibilityNodeInfo f : found) if (f.isVisibleToUser()) return f;
        return null;
    }

    private AccessibilityNodeInfo visibleTextContaining(String part) {
        AccessibilityNodeInfo root = targetRoot();
        if (root == null) return null;
        List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByText(part);
        if (found == null) return null;
        for (AccessibilityNodeInfo n : found) if (n.isVisibleToUser()) return n;
        return null;
    }

    private static final String ID_MODE_STATUS = "kr.co.ceragem.iot:id/page_widget_04";

    /** 설정한 모드들(쉼표 구분)을 순서대로 넘겨 가며 각각 ▶를 누른다. 예: 릴렉스 모드 → 음파 진동 마사지1 */
    private Result runMassage(Config c, int dev) {
        sleep(pick(1500, 1000, 700));
        List<String> pg = pagesOverride != null ? pagesOverride : c.pagesFor(dev);
        if (pg.isEmpty()) return Result.skip("선택된 부위 없음");
        return runPages(c, pg, null, false);
    }

    /** 첫 번째 페이지(척추)부터 차례로, 적힌 번호의 페이지에서 ▶를 누른다. 모드 이름은 보지 않는다. */
    private Result runPages(
            Config c, List<String> pageList, java.util.Set<Integer> stopSet, boolean readOnly) {
        List<Integer> pages = new ArrayList<>();
        for (String s : pageList) {
            int n;
            try {
                n = Integer.parseInt(s);
            } catch (NumberFormatException e) {
                continue;
            }
            if (n >= 1 && n <= 5 && !pages.contains(n)) pages.add(n);
        }
        if (pages.isEmpty()) return Result.fail("실행할 페이지 번호가 잘못됨 (설정 확인)");
        java.util.Collections.sort(pages);
        String pid = (c.playId == null || c.playId.trim().isEmpty()) ? ID_PLAY : c.playId.trim();

        showModePages();
        goToFirstPage();
        return new PageRun().execute(pages, pid, stopSet, readOnly);
    }

    private final class PageRun {
        List<String> started = new ArrayList<>(),
                already = new ArrayList<>(),
                unsure = new ArrayList<>(),
                failed = new ArrayList<>();
        List<String> stopped = new ArrayList<>(),
                idle = new ArrayList<>(),
                seen = new ArrayList<>();
        int setB = 0, clrB = 0; // 알게 된 상태 변화 (Config.ST_*)
        boolean pressedStop = false; // 멈추려고 ▶를 이미 눌렀으면 자동 재시도 금지(한 번 더 누르면 다시 시작됨)
        int readBits = 0, readMask = 0; // 점검: 작동 중인 부위 / 읽은 부위
        // 지나온 페이지의 모드 이름(같은 페이지를 두 번 누르지 않기 위해)
        final java.util.Set<String> visited = new java.util.HashSet<>();
        int current = 1;

        Result execute(
                List<Integer> pages, String pid, java.util.Set<Integer> stopSet, boolean readOnly) {
            String first = centeredTitle();
            if (!first.isEmpty()) visited.add(first);
            for (int target : pages) {
                if (stopRequested) break;
                showModePages();
                // 페이지 이름이 화면에 자리 잡을 때까지(진행 화면에서 돌아온 직후 등)
                waitFor(() -> centeredTitle().isEmpty() ? null : targetRoot(), 3000);
                // 한 칸씩 넘기고, 가운데 모드 이름이 '처음 보는 이름'으로 바뀐 것을 확인한다
                advance(target, pages);
                if (target == 2 && current == 2 && !norm(centeredTitle()).contains("음파")
                        && !stopRequested) {
                    log("복부 페이지 재탐색 — 실행 버튼은 누르지 않음");
                    goToFirstPage();
                    visited.clear();
                    current = 1;
                    advance(target, pages);
                }
                if (current != target) {
                    issues++;
                    failed.add(target + "번 페이지로 못 넘어감");
                    continue;
                }
                process(target, pid, stopSet != null && stopSet.contains(target), readOnly);
                if (!unsure.isEmpty()) break;
            }
            if (stopRequested) return Result.fail("중지됨").noRetry();
            return readOnly ? readResult() : actionResult();
        }

        private void advance(int target, List<Integer> pages) {
            while (current < target && !stopRequested) {
                final String before = centeredTitle();
                if (before.isEmpty()) {
                    log("⚠ 가운데 모드 이름을 읽지 못해 넘기지 않음");
                    snapshot("모드 이름 읽기 실패");
                    break;
                }
                visited.add(before);
                if (current == 1 && !pages.contains(1)) {
                    log("1번 페이지(누르지 않음) 상태 '" + centeredPageTexts()[1] + "'");
                }
                if (!scrollModePager(true)) swipeCarousel(true);
                AccessibilityNodeInfo moved =
                        waitFor(
                                () -> {
                                    String t = centeredTitle();
                                    return (!t.isEmpty() && !visited.contains(t))
                                            ? targetRoot()
                                            : null;
                                },
                                pick(2500, 2000, 1500));
                if (moved == null) {
                    swipeCarousel(true); // 한 번 더 손가락으로 밀어 본다
                    moved =
                            waitFor(
                                    () -> {
                                        String t = centeredTitle();
                                        return (!t.isEmpty() && !visited.contains(t))
                                                ? targetRoot()
                                                : null;
                                    },
                                    pick(2500, 2000, 1500));
                }
                if (moved == null) {
                    log("⚠ " + (current + 1) + "번 페이지로 넘어가지 않음 (가운데 '" + centeredTitle() + "')");
                    snapshot((current + 1) + "번 페이지 넘김 실패");
                    break;
                }
                current++;
                log(current + "번 페이지로 넘김: '" + before + "' → '" + centeredTitle() + "'");
            }
        }

        private String[] stablePage(int target, String want) {
            String[] ct0 = centeredPageTexts();
            if (target > 1) {
                // 페이지가 완전히 자리 잡은 뒤에 읽고 누른다 (넘기자마자 누르면 먹지 않는 것으로 보임)
                sleep(pick(600, 400, 250));
                ct0 = centeredPageTexts();
                // 앞 페이지(척추)의 '스캔 대기·척추 스캔중'이 비쳐 보이는 동안은 이 페이지의 진짜 상태가 아니다.
                // 진짜 글자로 바뀔 때까지 잠깐만 기다린다.
                long tw = android.os.SystemClock.elapsedRealtime();
                long lim = 2500;
                while (!stopRequested
                        && android.os.SystemClock.elapsedRealtime() - tw < lim
                        && (!ct0[0].trim().equals(want) || isScanMirror(ct0[1]))) {
                    sleep(150);
                    ct0 = centeredPageTexts();
                }
            }
            return ct0;
        }

        private void process(int target, String pidW, boolean isStop, boolean readOnly) {
            final String want = centeredTitle();
            String[] ct = stablePage(target, want);
            final String cst = norm(ct[1]);
            final String clabel = ct[0].trim().isEmpty() ? target + "번" : ct[0].trim();
            final int bit = target == 1 ? Config.ST_SPINE : target == 2 ? Config.ST_ABD : 0;
            boolean abdomen = norm(want).contains("음파");
            if (want.isEmpty()
                    || !ct[0].trim().equals(want)
                    || cst.isEmpty()
                    || (target == 1 && (abdomen || norm(want).toUpperCase(Locale.ROOT).contains("LED")
                            || norm(want).contains("생리통")))
                    || (target == 2 && (!abdomen || isScanMirror(ct[1])))) {
                failed.add(target + "번 페이지 이름 또는 상태 확인 실패");
                return;
            }
            final boolean runningNow = !cst.equals("마사지대기");
            log(target + "번 페이지 " + want + " 상태 " + cst);
            if (readOnly) {
                visited.add(want);
                readMask |= bit;
                if (runningNow) readBits |= bit;
                seen.add(clabel + (runningNow ? " 작동 중(" + ct[1].trim() + ")" : " 멈춤"));
                return;
            }

            if (runningNow != isStop) {
                visited.add(want);
                if (runningNow) {
                    already.add(clabel + "(" + ct[1].trim() + ")");
                    setB |= bit;
                } else {
                    idle.add(clabel);
                    clrB |= bit;
                }
                return;
            }
            operate(target, pidW, want, bit, isStop);
        }

        private void operate(int target, String pidW, String want, int bit, boolean isStop) {
            AccessibilityNodeInfo play =
                    waitFor(
                            () -> {
                                AccessibilityNodeInfo p = findCenteredById(pidW);
                                if (p == null) return null;
                                String t = pageTexts(p)[0].trim();
                                // 2번째 이후 페이지는 ▶가 '지금 가운데 이름'의 페이지 안에 있을 때만 (이름이 비어 있어도 안 누름)
                                return t.equals(want) ? p : null;
                            },
                            pick(3000, 2500, 2000));
            if (play == null) {
                issues++;
                log(target + "번 페이지('" + want + "') ▶ 못 찾음");
                snapshot(target + "번 페이지 ▶ 못 찾음");
                failed.add(target + "번 페이지 ▶ 못 찾음");
                return;
            }
            visited.add(want);
            String[] ts = pageTexts(play);
            String label = ts[0].isEmpty() ? target + "번" : ts[0];
            String st = norm(ts[1]);
            if (stopRequested
                    || !play.isEnabled()
                    || !play.isVisibleToUser()
                    || st.isEmpty()
                    || !ts[0].trim().equals(want)
                    || !centeredTitle().equals(want)) {
                failed.add(label + " 조작 직전 상태 확인 실패");
                return;
            }

            if (target > 1 && !readyToToggle(target, ts, want, label, bit, isStop)) return;
            if (isStop) stopPage(play, want, label, bit);
            else if (target == 1 && !st.equals("마사지대기")) {
                already.add(label);
                setB |= bit;
            } else startPage(play, want, label, bit, target);
        }

        private boolean readyToToggle(
                int target, String[] ts, String want, String label, int bit, boolean isStop) {
            String st = norm(ts[1]);
            // 누르기 직전에 한 번 더: 이 ▶가 이 페이지 것이고 상태가 읽은 그대로인지
            boolean titleOk = ts[0].trim().equals(want) && centeredTitle().equals(want);
            boolean mirror = isScanMirror(ts[1]);
            boolean idleNow = st.equals("마사지대기");
            if (!titleOk || mirror || (isStop ? idleNow : !idleNow)) {
                if (titleOk && !mirror && isStop && idleNow) {
                    idle.add(label);
                    clrB |= bit;
                } else if (titleOk && !mirror && !isStop && !idleNow) {
                    already.add(label + "(" + ts[1].trim() + ")");
                    setB |= bit;
                } else {
                    issues++;
                    log(
                            "⚠ "
                                    + target
                                    + "번 페이지 ▶ 누르기 직전 확인 실패 (이름 '"
                                    + ts[0]
                                    + "', 상태 '"
                                    + ts[1]
                                    + "')");
                    snapshot(target + "번 페이지 ▶ 확인 실패");
                    failed.add(label + " 확인 실패 — 누르지 않음");
                }
                return false;
            }
            return true;
        }

        private void stopPage(AccessibilityNodeInfo play, String want, String label, int bit) {
            if (!pressPlay(play)) {
                failed.add(label + " 멈추기 누르기 실패");
                return;
            }
            pressedStop = true;
            sleep(pick(900, 600, 400));
            confirmDialogIfAny();
            if (waitFor(
                            () -> {
                                String[] now = centeredPageTexts();
                                return want.equals(now[0].trim()) && norm(now[1]).equals("마사지대기")
                                        ? targetRoot()
                                        : null;
                            },
                            4000)
                    == null) {
                failed.add(label + " 멈춤 확인 실패");
                return;
            }
            stopped.add(label);
            clrB |= bit;
        }

        private void startPage(
                AccessibilityNodeInfo play, String want, String label, int bit, int target) {
            if (!pressPlay(play)) {
                failed.add(label + " ▶ 누르기 실패");
                return;
            }

            AccessibilityNodeInfo changed =
                    waitFor(
                            () -> {
                                String[] now = centeredPageTexts();
                                String state = norm(now[1]);
                                return want.equals(now[0].trim())
                                                && !state.isEmpty()
                                                && !state.equals("마사지대기")
                                                && (target == 1 || !isScanMirror(state))
                                        ? targetRoot()
                                        : null;
                            },
                            4000);
            if (changed == null) {
                unsure.add(label);
                return;
            } else {
                started.add(label);
                setB |= bit;
            }
        }

        private Result readResult() {
            Result r;
            String m = seen.isEmpty() ? "" : String.join(" / ", seen);
            if (!failed.isEmpty()) m += (m.isEmpty() ? "" : " / ") + String.join(", ", failed);
            if (readMask == (Config.ST_SPINE | Config.ST_ABD)) {
                r = Result.ok(m);
                r.actual = Config.ST_POWER | readBits;
            } else {
                r = Result.fail(m.isEmpty() ? "화면을 읽지 못함" : m + " (일부만 읽음)");
            }
            return r;
        }

        private Result actionResult() {
            StringBuilder msg = new StringBuilder();
            if (!started.isEmpty()) msg.append(String.join(" + ", started)).append(" 작동 시작");
            if (!stopped.isEmpty())
                msg.append(msg.length() > 0 ? " / " : "")
                        .append(String.join(" + ", stopped))
                        .append(" 멈춤");
            if (!already.isEmpty())
                msg.append(msg.length() > 0 ? " / " : "")
                        .append(String.join(" + ", already))
                        .append(" 이미 작동 중");
            if (!idle.isEmpty())
                msg.append(msg.length() > 0 ? " / " : "")
                        .append(String.join(" + ", idle))
                        .append(" 이미 멈춰 있음");
            if (!unsure.isEmpty())
                msg.append(msg.length() > 0 ? " / " : "")
                        .append(String.join(" + ", unsure))
                        .append(" 누름(확인 안 됨)");
            return finishAction(msg);
        }

        private Result finishAction(StringBuilder msg) {
            if (setB != 0) setB |= Config.ST_POWER;
            Result res;
            if (!failed.isEmpty()) {
                msg.append(msg.length() > 0 ? " / " : "").append(String.join(", ", failed));
                Result f = Result.fail(msg.toString());
                res =
                        (started.isEmpty() && unsure.isEmpty() && stopped.isEmpty() && !pressedStop)
                                ? f
                                : f.noRetry();
                res.unverified = !unsure.isEmpty();
            } else if (!unsure.isEmpty()) {
                res = Result.fail(msg.toString());
                res.noRetry();
                res.unverified = true;
            } else if (started.isEmpty() && unsure.isEmpty() && stopped.isEmpty()) {
                res = Result.skip(msg.toString());
            } else {
                res = Result.ok(msg.toString());
            }
            res.setBits = setB;
            res.clearBits = clrB;
            return res;
        }
    }

    private boolean pressPlay(AccessibilityNodeInfo play) {
        return !stopRequested
                && targetRoot() != null
                && play.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    /** 복부(2번 페이지)만 멈춘다. 이미 멈춰 있으면 누르지 않는다. */
    private Result stopAbdomen(Config c) {
        sleep(pick(1500, 1000, 700));
        List<String> pg = new ArrayList<>();
        pg.add("2");
        java.util.Set<Integer> stopSet = new java.util.TreeSet<>();
        stopSet.add(2);
        return runPages(c, pg, stopSet, false);
    }

    /** 점검: 누르지 않고 척추(1번)·복부(2번) 페이지의 상태 글자만 읽는다. */
    private Result checkDevice(Config c) {
        sleep(pick(1200, 800, 500));
        List<String> both = new ArrayList<>();
        both.add("1");
        both.add("2");
        return runPages(c, both, null, true);
    }

    /** 점검 결과를 일괄조작이 알던 상태와 비교해 문장으로 만들고, 다른 기기를 표시한다. */
    private String finishCheck(
            Config c,
            java.util.Map<Integer, Integer> before,
            java.util.Map<Integer, Integer> actual) {
        List<Integer> diffs = new ArrayList<>();
        List<String> unread = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= c.count; i++) {
            Integer a = actual.get(i);
            if (a == null) {
                unread.add(String.format(java.util.Locale.US, "%02d", i));
                continue;
            }
            Integer e0 = before.get(i);
            int e = e0 == null ? 0 : e0;
            if (e != a) {
                diffs.add(i);
                sb.append(
                        String.format(
                                java.util.Locale.US,
                                "%02d번  일괄조작: %s  →  세라젬 앱: %s\n",
                                i,
                                describeStatus(e),
                                describeStatus(a)));
            }
        }
        Config.setDiffDevs(this, diffs);
        // 다른 기기는 '기준'을 실제 상태로 맞춘다 → 선택과 다른 기기가 '수정됨'이 되고, 적용(고치기)이 선택대로 맞춘다
        Config.baselineFromActual(this, c, actual, diffs);
        int fixable = 0;
        for (int d : diffs) {
            int a = actual.get(d);
            if (c.selSpine.contains(d) != ((a & Config.ST_SPINE) != 0)
                    || c.selAbd.contains(d) != ((a & Config.ST_ABD) != 0)) fixable++;
        }
        StringBuilder out = new StringBuilder();
        if (diffs.isEmpty() && !unread.isEmpty()) out.append("점검 미완료 — 읽지 못한 기기는 비교하지 않았습니다.");
        else if (diffs.isEmpty()) out.append("점검 결과: 일괄조작과 세라젬 앱이 동일해요.");
        else out.append("점검 결과: ").append(diffs.size()).append("대가 달라요.\n").append(sb);
        if (!unread.isEmpty()) out.append("\n읽지 못한 기기: ").append(String.join(", ", unread));
        String text = out.toString().trim();
        MainActivity.pendingCheck =
                new String[] {
                    !unread.isEmpty() ? "점검 미완료" : diffs.isEmpty() ? "동일해요" : "다른 부분이 있어요",
                    text,
                    fixable > 0 && unread.isEmpty() ? "fix" : ""
                };
        return text + "\n";
    }

    private static String describeStatus(int st) {
        if ((st & Config.ST_POWER) == 0 && (st & (Config.ST_SPINE | Config.ST_ABD)) == 0)
            return "꺼짐";
        StringBuilder b = new StringBuilder();
        if ((st & Config.ST_SPINE) != 0) b.append("척추 작동");
        if ((st & Config.ST_ABD) != 0) b.append(b.length() > 0 ? " + " : "").append("복부 작동");
        return b.length() == 0 ? "켜짐(작동 없음)" : b.toString();
    }

    private long lastNetAlert = 0;
    private int netAlerts = 0;

    /** '네트워크 알림 — 네트워크 상태를 확인해주세요' 창이 떠 있으면 확인을 눌러 닫는다. 닫았으면 true. */
    private boolean dismissNetworkAlert() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (lastNetAlert > 0 && now - lastNetAlert < 700) return false; // 너무 자주 검사하지 않음
        AccessibilityNodeInfo msg = textContaining("네트워크 상태를 확인");
        if (msg == null) return false;
        lastNetAlert = now;
        netAlerts++;
        AccessibilityNodeInfo okBtn = visibleText("확인");
        log("⚠ 네트워크 알림 창 (" + netAlerts + "번째) — 확인 누름");
        if (okBtn != null) clickNode(okBtn);
        else if (!stopRequested && targetRoot() != null) performGlobalAction(GLOBAL_ACTION_BACK);
        sleep(pick(1500, 1200, 1000)); // 세라젬 앱이 다시 연결할 시간
        return true;
    }

    /** 화면에 보이는 글자 중 일부가 들어간 것. */
    private AccessibilityNodeInfo textContaining(String part) {
        AccessibilityNodeInfo root = targetRoot();
        if (root == null) return null;
        List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByText(part);
        if (found == null) return null;
        for (AccessibilityNodeInfo n : found) if (n.isVisibleToUser()) return n;
        return null;
    }

    /**
     * '기기와 연결이 해제 되었습니다'(다른 폰이 연결 중이거나 통신 끊김) 또는 '네트워크 알림' 창 처리.
     * 연결 해제면 '연결하기'를 한 번 눌러 보고, 그래도 안 되면 기기 상태 실패로 돌려준다.
     */
    private Result checkDisconnected() {
        dismissNetworkAlert();
        if (textContaining("연결이 해제") == null) return null;
        log("기기 연결 해제 화면 — '연결하기' 시도");
        snapshot("기기 연결 해제");
        AccessibilityNodeInfo btn = visibleText("연결하기");
        if (btn != null) {
            clickNode(btn);
            AccessibilityNodeInfo back =
                    waitFor(
                            () ->
                                    textContaining("연결이 해제") == null
                                                    && (findById(ID_POWER_OFF) != null
                                                            || findById(Config.DEFAULT_POWER_ID)
                                                                    != null)
                                            ? targetRoot()
                                            : null,
                            8000);
            if (back != null) {
                log("다시 연결됨");
                return null;
            }
        }
        return Result.fail("기기 연결 끊김 (다른 폰이 연결 중이거나 통신 문제)").expected();
    }

    /** 모드 넘기기를 맨 앞 페이지로 되돌리고 이름이 자리 잡을 때까지 기다린다. */
    private void goToFirstPage() {
        waitFor(() -> centeredTitle().isEmpty() ? null : targetRoot(), 3000);
        for (int i = 0; i < 5 && !stopRequested; i++) {
            final String before = centeredTitle();
            if (!scrollModePager(false)) break;
            waitFor(
                    () -> {
                        String t = centeredTitle();
                        return (!t.isEmpty() && !t.equals(before)) ? targetRoot() : null;
                    },
                    pick(1200, 900, 700));
        }
        waitFor(() -> centeredTitle().isEmpty() ? null : targetRoot(), 2000);
    }

    /** 화면 가운데 모드 페이지의 이름(예: 릴렉스 모드). */
    private String centeredTitle() {
        AccessibilityNodeInfo t = findCenteredById(ID_MODE_TITLE);
        return t == null || t.getText() == null ? "" : t.getText().toString().trim();
    }

    /** 화면 가운데 페이지의 [모드 이름, 상태 글자] — ▶ 버튼 없이 제목과 같은 칸의 상태 글자를 읽는다. */
    private String[] centeredPageTexts() {
        AccessibilityNodeInfo t = findCenteredById(ID_MODE_TITLE);
        if (t == null) return new String[] {"", ""};
        String title = t.getText() == null ? "" : t.getText().toString();
        String status = "";
        AccessibilityNodeInfo page = t.getParent();
        if (page != null) {
            for (int i = 0; i < page.getChildCount(); i++) {
                AccessibilityNodeInfo ch = page.getChild(i);
                if (ch != null
                        && ID_MODE_STATUS.equals(ch.getViewIdResourceName())
                        && ch.getText() != null) {
                    status = ch.getText().toString();
                    break;
                }
            }
        }
        return new String[] {title, status};
    }

    /** 2번째 이후 페이지의 상태 글자가 비었거나 앞 페이지(척추)의 스캔 글자가 비쳐 보이는 것이면 true. */
    private boolean isScanMirror(String raw) {
        String n = norm(raw);
        return n.isEmpty() || n.contains("스캔");
    }

    /** ▶ 버튼이 속한 페이지의 [모드 이름, 상태 글자]. */
    private String[] pageTexts(AccessibilityNodeInfo play) {
        String title = "", status = "";
        AccessibilityNodeInfo page = play.getParent();
        if (page != null) {
            for (int i = 0; i < page.getChildCount(); i++) {
                AccessibilityNodeInfo ch = page.getChild(i);
                if (ch == null || ch.getText() == null) continue;
                String id = ch.getViewIdResourceName();
                if (ID_MODE_TITLE.equals(id)) title = ch.getText().toString();
                else if (ID_MODE_STATUS.equals(id)) status = ch.getText().toString();
            }
        }
        return new String[] {title, status};
    }

    /** 그 모드가 이미 돌아가는 중인지: 상태 글자가 있고 '마사지 대기'가 아니면 작동 중. */
    /** "척추 스캔중" 같은 진행 화면이 앞에 있으면 모드 넘기기 화면으로 되돌린다. */
    private AccessibilityNodeInfo targetRoot() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        return root != null
                        && root.getPackageName() != null
                        && Config.TARGET_PKG.contentEquals(root.getPackageName())
                ? root
                : null;
    }

    private void showModePages() {
        if (stopRequested) return;
        AccessibilityNodeInfo prog = findById(ID_PROGRESS);
        if (prog == null || !prog.isVisibleToUser()) return;
        AccessibilityNodeInfo pages = findById(ID_DETAIL_PAGES);
        if (pages == null) return;
        pages.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        waitFor(
                () -> {
                    AccessibilityNodeInfo p = findById(ID_PROGRESS);
                    return (p == null || !p.isVisibleToUser()) ? targetRoot() : null;
                },
                2500);
        sleep(pick(800, 500, 300));
    }

    /**
     * 원하는 모드 이름이 적힌 페이지 안의 ▶ 버튼.
     * 모드 페이지마다 ▶가 하나씩 있으므로, 같은 페이지의 제목(page_widget_03)으로 고른다.
     */
    // ---------------------------------------------------------------- 세라젬 화면 조작

    /**
     * '네트워크 연결안됨'에서 회복 시도 (딱 한 번): 앱 재실행 → 3초 기다림. 연결되면 그 기기의 목록 카드를, 안 되면 null.
     * 한 기기 때문에 오래 붙잡혀 있으면 다른 기기들이 늦게 시작되므로, 안 되면 바로 건너뛰고 다음 기기로 간다.
     */
    private AccessibilityNodeInfo recoverNetDown(Config c, String name) {
        issues++;
        log(
                "⚠ 목록에 '네트워크 연결안됨' — 세라젬 앱을 한 번 다시 엶 ("
                        + (netRetryPass ? "안 되면 이 기기는 건너뜀)" : "안 되면 정상 기기를 먼저 하고 마지막에 다시 확인)"));
        AccessibilityNodeInfo restored = waitCardNetUp(name, 1500);
        if (restored != null) return restored;
        relaunchReason = name + " 네트워크 연결안됨";
        if (!stopRequested && launchTarget()) {
            AccessibilityNodeInfo fresh = findCard(c, name, true);
            if (fresh != null) {
                return isNetDown(collectText(fresh)) ? waitCardNetUp(name, 3000) : fresh;
            }
        }
        return null;
    }

    private static boolean isNetDown(String listText) {
        if (listText == null) return false;
        String n = listText.replace(" ", "");
        return n.contains("연결안됨") || n.contains("연결이해제");
    }

    /** 목록의 그 기기 카드 글자에서 '연결안됨'이 사라지면 그 카드를, ms 안에 안 사라지면 null. */
    private AccessibilityNodeInfo waitCardNetUp(String name, long ms) {
        long t0 = android.os.SystemClock.elapsedRealtime();
        while (!stopRequested && android.os.SystemClock.elapsedRealtime() - t0 < ms) {
            sleep(500);
            AccessibilityNodeInfo t = findExactText(name);
            if (t != null && t.isVisibleToUser()) {
                AccessibilityNodeInfo cn = containerOf(t);
                if (!isNetDown(collectText(cn))) return cn;
            }
        }
        return null;
    }

    private boolean launchTarget() {
        log("세라젬 앱 새로 열기 — 이유: " + relaunchReason);
        relaunchReason = "이유 미상";
        Intent i = getPackageManager().getLaunchIntentForPackage(Config.TARGET_PKG);
        if (i == null) {
            log("세라젬 IoT 앱이 설치되어 있지 않거나 열 수 없음");
            return false;
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        try {
            startActivity(i);
        } catch (Exception e) {
            return false;
        }
        sleep(1500);
        return true;
    }

    /** 목록이 뜰 때까지 기다린 뒤, 필요하면 스크롤하면서 기기 카드를 찾는다. */
    private AccessibilityNodeInfo findCard(Config c, String name, boolean fresh) {
        final String head = c.prefix.trim();
        AccessibilityNodeInfo any =
                waitFor(
                        () -> {
                            if (fresh) dismissPopups();
                            return findTextStartingWith(head);
                        },
                        fresh ? 25000 : 4000);
        if (any == null) return null;
        sleep(fresh ? 1500 : pick(600, 300, 100)); // 기기 상태 글자가 새로 고쳐질 시간

        return searchCards(c, name, head);
    }

    private AccessibilityNodeInfo searchCards(Config c, String name, String head) {
        boolean forward = true;
        String previous = "";
        int span = Math.max(12, c.count + 1);
        for (int i = 0; i < span * 2 && !stopRequested; i++) {
            if (!isListScreen(c) && waitFor(() -> isListScreen(c) ? targetRoot() : null, 1800) == null) return null;
            AccessibilityNodeInfo t = findExactText(name);
            if (t != null && t.isVisibleToUser()) {
                if (speed >= 2) return containerOf(t);
                sleep(400);
                AccessibilityNodeInfo again = findExactText(name);
                return again != null && again.isVisibleToUser() ? containerOf(again) : null;
            }
            String visible = visibleDevices(head);
            if (visible.equals(previous) || i == span) {
                if (!forward && visible.equals(previous)) break;
                forward = false;
            }
            previous = visible;
            if (!scrollList(forward)) swipeList(forward);
            sleep(pick(900, 700, 450));
        }
        AccessibilityNodeInfo t = findExactText(name);
        return stopRequested || !isListScreen(c) || t == null || !t.isVisibleToUser() ? null : containerOf(t);
    }

    /** 기기 화면에서 뒤로 가서 목록이 다시 보이면 true. */
    private boolean returnToList(Config c) {
        dismissNetworkAlert();
        if (isListScreen(c)) return true;
        for (int i = 0; i < 3 && !stopRequested; i++) {
            if (dismissNetworkAlert() && isListScreen(c)) return true;
            AccessibilityNodeInfo root = targetRoot();
            // 세라젬 앱 밖(홈 화면 등)이면 더 누르지 않는다 — 다음 기기에서 앱을 새로 연다
            if (root == null
                    || root.getPackageName() == null
                    || !Config.TARGET_PKG.contentEquals(root.getPackageName())) {
                log("세라젬 앱 밖으로 나가 있음 — 뒤로가기 중단");
                return false;
            }
            // 앱 안의 ← 버튼을 먼저 쓰고, 없으면 시스템 뒤로가기
            AccessibilityNodeInfo backBtn = findById(ID_DETAIL_BACK);
            if (backBtn != null
                    && backBtn.isVisibleToUser()
                    && backBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                // ok
            } else {
                if (!stopRequested && targetRoot() != null) performGlobalAction(GLOBAL_ACTION_BACK);
            }
            // 목록이 다시 그려지는 데 통신 때문에 시간이 걸릴 수 있어 넉넉히 기다린다
            AccessibilityNodeInfo list = waitFor(() -> isListScreen(c) ? targetRoot() : null, 3500);
            if (list != null) return true;
        }
        return false;
    }

    /** 기기 목록 화면인지: 기기 이름은 보이고, 기기 화면 버튼들은 없음. */
    private boolean isListScreen(Config c) {
        if (findTextStartingWith(c.prefix.trim()) == null) return false;
        AccessibilityNodeInfo d = findById(ID_DETAIL_BACK);
        if (d != null && d.isVisibleToUser()) return false;
        d = findById(c.powerId);
        return d == null || !d.isVisibleToUser();
    }

    private void dismissPopups() {
        dismissNetworkAlert();
        String[] labels = {"오늘 하루 보지 않기", "다시 보지 않기", "닫기"};
        for (String l : labels) {
            AccessibilityNodeInfo n = findExactText(l);
            if (n != null) {
                clickNode(n);
                sleep(500);
            }
        }
    }

    private boolean isModeCentered(String mode) {
        Rect screen = screenRect();
        if (screen == null) return false;
        String want = norm(mode);
        java.util.Set<AccessibilityNodeInfo> cands = new java.util.LinkedHashSet<>();
        AccessibilityNodeInfo root = targetRoot();
        if (root != null) {
            List<AccessibilityNodeInfo> byId =
                    root.findAccessibilityNodeInfosByViewId(ID_MODE_TITLE);
            if (byId != null) cands.addAll(byId);
        }
        cands.addAll(findAllExactText(mode));
        for (AccessibilityNodeInfo n : cands) {
            if (!norm(n.getText()).equals(want)) continue;
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (!n.isVisibleToUser() || r.width() <= 0 || r.left < screen.left) continue;
            if (Math.abs(r.centerX() - screen.centerX()) < screen.width() * 0.18) return true;
        }
        // 좌표가 이상하게 나오는 경우: 화면에 보이는 모드 제목이 원하는 것 하나뿐이면 맞는 것으로 본다
        int visible = 0;
        boolean match = false;
        for (AccessibilityNodeInfo n : cands) {
            if (!ID_MODE_TITLE.equals(n.getViewIdResourceName()) || !n.isVisibleToUser()) continue;
            visible++;
            if (norm(n.getText()).equals(want)) match = true;
        }
        return visible == 1 && match;
    }

    /** 모드 넘기기 화면을 접근성 스크롤로 한 칸 넘긴다. */
    private boolean scrollModePager(boolean toNext) {
        AccessibilityNodeInfo pager = findById(ID_MODE_PAGES);
        if (pager == null || !pager.isScrollable()) return false;
        return pager.performAction(
                toNext
                        ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
    }

    /** 같은 ID가 여러 장(모드 페이지마다)에 있을 때 화면 가운데에 있는 것. */
    private AccessibilityNodeInfo findCenteredById(String id) {
        AccessibilityNodeInfo root = targetRoot();
        Rect screen = screenRect();
        if (root == null || screen == null) return null;
        List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByViewId(id);
        if (found == null) return null;
        AccessibilityNodeInfo best = null;
        int bestD = Integer.MAX_VALUE;
        for (AccessibilityNodeInfo n : found) {
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (!n.isVisibleToUser() || r.width() <= 0 || r.left < screen.left) continue;
            int d = Math.abs(r.centerX() - screen.centerX());
            if (d < bestD) {
                bestD = d;
                best = n;
            }
        }
        if (best == null) {
            // 좌표가 이상하게 나오는 화면: 보이는 것이 딱 하나면 그것을 쓴다
            AccessibilityNodeInfo only = null;
            int cnt = 0;
            for (AccessibilityNodeInfo n : found) {
                if (n.isVisibleToUser()) {
                    cnt++;
                    only = n;
                }
            }
            if (cnt == 1) best = only;
        }
        return best;
    }

    private void swipeCarousel(boolean toNext) {
        Rect screen = screenRect();
        if (screen == null) return;
        int y = (int) (screen.top + screen.height() * 0.3);
        AccessibilityNodeInfo anchor = statusAnchor();
        if (anchor != null) {
            Rect r = new Rect();
            anchor.getBoundsInScreen(r);
            y = r.centerY();
        }
        int left = (int) (screen.left + screen.width() * 0.18);
        int right = (int) (screen.left + screen.width() * 0.82);
        if (toNext) swipe(right, y, left, y, 300);
        else swipe(left, y, right, y, 300);
    }

    /** 전원 끄기 확인 창이 뜨면 확인 쪽 버튼을 누른다. */
    private void confirmDialogIfAny() {
        String[] labels = {"전원 끄기", "끄기", "확인", "예", "네"};
        long end = android.os.SystemClock.elapsedRealtime() + pick(2000, 1500, 1200);
        while (android.os.SystemClock.elapsedRealtime() < end && !stopRequested) {
            for (String l : labels) {
                AccessibilityNodeInfo n = visibleText(l);
                if (n != null) {
                    clickNode(n);
                    sleep(300);
                    return;
                }
            }
            sleep(150);
        }
    }

    /** 원 안의 "마사지 대기" 글자. ▶ 버튼 위치와 모드 넘기기 높이의 기준점. */
    private AccessibilityNodeInfo statusAnchor() {
        AccessibilityNodeInfo n = findExactText("마사지 대기");
        if (n == null) n = findExactText("마사지 중");
        return n;
    }

    /**
     * 켜진 기기 화면 오른쪽 위의 붉은 테두리 전원 버튼.
     * 1) 이름·설명에 power/전원이 들어간 버튼 → 2) 오른쪽 위 영역의 작은 버튼 중 가장 아래쪽(⋯ 메뉴 아래).
     */
    private AccessibilityNodeInfo findOffButton() {
        return findById(ID_POWER_OFF);
    }

    // ---------------------------------------------------------------- 문제 리포트

    private void log(String msg) {
        String t = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date());
        synchronized (diag) {
            if (diag.length() < 400000) diag.append(t).append("  ").append(msg).append('\n');
        }
    }

    /** 지금 화면에서 보이는 요소(ID·글자가 있는 것)만 간단히 기록. */
    private void snapshot(String reason) {
        StringBuilder sb = new StringBuilder();
        AccessibilityNodeInfo root = targetRoot();
        sb.append("    ┌ 화면 기록: ").append(reason);
        if (root == null) {
            sb.append(" — 화면을 읽지 못함\n");
        } else {
            sb.append(" — 앱 ").append(root.getPackageName()).append('\n');
            int lines = 0;
            for (AccessibilityNodeInfo n : allNodes(root)) {
                if (!n.isVisibleToUser()) continue;
                String id = n.getViewIdResourceName();
                CharSequence tx = n.getText(), ds = n.getContentDescription();
                if (id == null && tx == null && ds == null) continue;
                Rect b = new Rect();
                n.getBoundsInScreen(b);
                sb.append("    │ ");
                if (id != null) sb.append(id.substring(id.indexOf('/') + 1));
                if (tx != null) sb.append(" \"").append(clean(tx.toString())).append('"');
                if (ds != null) sb.append(" desc=\"").append(clean(ds.toString())).append('"');
                if (n.isClickable()) sb.append(" [C]");
                sb.append(' ').append(b.toShortString()).append('\n');
                if (++lines >= 120) {
                    sb.append("    │ …(이하 생략)\n");
                    break;
                }
            }
        }
        sb.append("    └\n");
        synchronized (diag) {
            if (diag.length() < 400000) diag.append(sb);
        }
    }

    /** 문제가 있었던 실행만 요약해서 실패 기록 모음에 쌓는다(화면 기록은 빼고 핵심 줄만). */
    private void recordFailHistory(int mode, String when, long secs, String resultLines) {
        String ver = "?";
        try {
            ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        StringBuilder b = new StringBuilder();
        b.append("[")
                .append(when)
                .append("] 전체 ")
                .append(modeLabel(mode))
                .append(" · ")
                .append(secs)
                .append("초 · v")
                .append(ver)
                .append('\n');
        for (String line : resultLines.split("\n")) {
            if (line.contains("화면 복귀 미확인")) b.append("⚠ ").append(line.substring(line.indexOf(' ')+1)).append('\n');
            else if (line.startsWith("❌ ")) b.append(line).append('\n');
            else if (line.contains("확인 안 됨"))
                b.append("❔ ").append(line.substring(line.indexOf(' ') + 1)).append('\n');
            else if (line.startsWith("⏹")) b.append(line).append('\n');
        }
        if (netAlerts > 0) b.append("네트워크 알림 ").append(netAlerts).append("번\n");
        appendHistoryDetails(b);
        FailHistory.append(this, b.toString().trim());
    }

    private void appendHistoryDetails(StringBuilder b) {
        String d;
        synchronized (diag) {
            d = diag.toString();
        }
        StringBuilder key = new StringBuilder();
        String device = "";
        for (String line : d.split("\n")) {
            if (line.startsWith("    ")) continue; // 화면 기록은 뺀다
            int sp = line.indexOf("  ");
            String body = sp > 0 ? line.substring(sp + 2) : line;
            if (body.startsWith("── ")) {
                device = body.substring(3);
                continue;
            }
            if (body.startsWith("온열 검증") || body.startsWith("온열 행 구조") || body.startsWith("온열 판독") || body.contains("❌")
                    || body.contains("⚠")
                    || body.contains("확인 안 됨")
                    || body.contains("다시 누름")
                    || body.contains("한 번 더")
                    || body.contains("연결")
                    || body.contains("못 ")
                    || (body.startsWith("세라젬 앱 새로 열기") && !body.contains("처음 시작"))) {
                key.append("  · ")
                        .append(line.substring(0, Math.max(0, sp)))
                        .append(' ')
                        .append(device.isEmpty() ? "" : device + ": ")
                        .append(body)
                        .append('\n');
            }
        }
        if (key.length() > 0) b.append("상세:\n").append(key);
    }

    private String saveIssueReport(String summary) {
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String text = buildReport(summary);
        MainActivity.lastIssueReport = text;
        return saveToDownloads("ceragem_report_" + ts + ".txt", text);
    }

    private String buildReport(String summary) {
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String ver = "?";
        try {
            ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        String ceragemVer = "?";
        try {
            ceragemVer = getPackageManager().getPackageInfo(Config.TARGET_PKG, 0).versionName;
        } catch (Exception ignored) {
        }
        StringBuilder r = new StringBuilder();
        r.append(issues > 0 ? "# 세라젬 일괄조작 문제 리포트 " : "# 세라젬 일괄조작 진행 기록 ")
                .append(ts)
                .append('\n')
                .append("일괄조작 앱 v")
                .append(ver)
                .append(" · 세라젬 IoT v")
                .append(ceragemVer)
                .append(" · ")
                .append(Build.MANUFACTURER)
                .append(' ')
                .append(Build.MODEL)
                .append(" · Android ")
                .append(Build.VERSION.RELEASE)
                .append("\n\n")
                .append("## 결과\n")
                .append(summary)
                .append("\n## 진행 기록\n");
        synchronized (diag) {
            r.append(diag);
        }
        return r.toString();
    }

    // ---------------------------------------------------------------- 화면 분석(덤프)

    public void dumpLater(int seconds) {
        toast(seconds + "초 뒤에 화면을 분석해요. 세라젬 앱 화면을 띄워 두세요.");
        main.postDelayed(() -> new Thread(this::doDump, "dump").start(), seconds * 1000L);
    }

    private void doDump() {
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        StringBuilder sb = new StringBuilder();
        sb.append("# 세라젬 화면 분석 ").append(ts).append('\n');
        AccessibilityNodeInfo root = targetRoot();
        if (root == null) {
            sb.append("(화면을 읽지 못했어요)\n");
        } else {
            sb.append("package=").append(root.getPackageName()).append('\n');
            sb.append("표시: C=누를 수 있음 S=스크롤 V=화면에 보임\n\n");
            dumpNode(root, 0, sb);
        }
        String text = sb.toString();
        String saved = saveToDownloads("ceragem_dump_" + ts + ".txt", text);
        toast(saved != null ? "분석 완료: " + saved : "분석 완료");
        showInApp(null, text);
    }

    private void dumpNode(AccessibilityNodeInfo n, int depth, StringBuilder sb) {
        if (n == null || depth > 40) return;
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        for (int i = 0; i < depth; i++) sb.append("  ");
        CharSequence cls = n.getClassName();
        String c = cls == null ? "?" : cls.toString();
        int dot = c.lastIndexOf('.');
        sb.append(dot >= 0 ? c.substring(dot + 1) : c);
        if (n.getViewIdResourceName() != null) sb.append(" id=").append(n.getViewIdResourceName());
        if (n.getText() != null)
            sb.append(" text=\"").append(clean(n.getText().toString())).append('"');
        if (n.getContentDescription() != null)
            sb.append(" desc=\"").append(clean(n.getContentDescription().toString())).append('"');
        StringBuilder flags = new StringBuilder();
        if (n.isClickable()) flags.append('C');
        if (n.isScrollable()) flags.append('S');
        if (n.isVisibleToUser()) flags.append('V');
        if (flags.length() > 0) sb.append(" [").append(flags).append(']');
        sb.append(' ').append(b.toShortString()).append('\n');
        for (int i = 0; i < n.getChildCount(); i++) dumpNode(n.getChild(i), depth + 1, sb);
    }

    private String saveToDownloads(String fileName, String text) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) return null;
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    if (os == null) return null;
                    os.write(data);
                }
                return "Download/" + fileName;
            } else {
                File dir = getExternalFilesDir(null);
                if (dir == null) return null;
                File f = new File(dir, fileName);
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(data);
                }
                return f.getAbsolutePath();
            }
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- 노드 도우미

    private AccessibilityNodeInfo waitFor(Finder f, long timeoutMs) {
        long end = android.os.SystemClock.elapsedRealtime() + timeoutMs;
        int extended = 0;
        while (android.os.SystemClock.elapsedRealtime() < end && !stopRequested) {
            // 세라젬 앱 통신이 불안정할 때 언제든 뜨는 '네트워크 알림' 창은 바로 닫고 계속 기다린다(연장은 3번까지)
            if (dismissNetworkAlert() && extended < 3) {
                end += 3000;
                extended++;
            }
            AccessibilityNodeInfo n = null;
            try {
                n = f.find();
            } catch (Exception ignored) {
            }
            if (n != null) return n;
            sleep(speed >= 2 ? 120 : 300);
        }
        return null;
    }

    private static String norm(CharSequence s) {
        return s == null ? "" : s.toString().replaceAll("\\s+", "");
    }

    private static String clean(String s) {
        return s.replace('\n', ' ').replaceAll("\\s+", " ").trim();
    }

    private List<AccessibilityNodeInfo> findAllExactText(String text) {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        AccessibilityNodeInfo root = targetRoot();
        if (root == null) return out;
        List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByText(text);
        if (found == null) return out;
        String want = norm(text);
        for (AccessibilityNodeInfo n : found) {
            if (norm(n.getText()).equals(want) || norm(n.getContentDescription()).equals(want))
                out.add(n);
        }
        return out;
    }

    private AccessibilityNodeInfo findExactText(String text) {
        AccessibilityNodeInfo fallback = null;
        for (AccessibilityNodeInfo n : findAllExactText(text)) {
            if (n.isVisibleToUser()) return n;
            if (fallback == null) fallback = n;
        }
        return fallback;
    }

    /** 화면에 실제로 보이는 경우에만 돌려준다. */
    private AccessibilityNodeInfo visibleText(String text) {
        for (AccessibilityNodeInfo n : findAllExactText(text)) if (n.isVisibleToUser()) return n;
        return null;
    }

    private AccessibilityNodeInfo findTextStartingWith(String head) {
        AccessibilityNodeInfo root = targetRoot();
        if (root == null) return null;
        List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByText(head);
        if (found == null) return null;
        String want = norm(head);
        for (AccessibilityNodeInfo n : found) {
            if (n.isVisibleToUser() && norm(n.getText()).startsWith(want)) return n;
        }
        return null;
    }

    private AccessibilityNodeInfo findById(String id) {
        AccessibilityNodeInfo root = targetRoot();
        if (root == null || id == null || id.isEmpty()) return null;
        List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByViewId(id);
        if (found == null || found.isEmpty()) return null;
        for (AccessibilityNodeInfo n : found) if (n.isVisibleToUser()) return n;
        return found.get(0);
    }

    private List<AccessibilityNodeInfo> allNodes(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        while (!q.isEmpty() && out.size() < 3000) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            out.add(n);
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo ch = n.getChild(i);
                if (ch != null) q.add(ch);
            }
        }
        return out;
    }

    private AccessibilityNodeInfo containerOf(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo cur = n;
        for (int i = 0; i < 6 && cur != null; i++) {
            if (cur.isClickable()) return cur;
            cur = cur.getParent();
        }
        AccessibilityNodeInfo p = n.getParent();
        return p != null ? p : n;
    }

    private String collectText(AccessibilityNodeInfo n) {
        StringBuilder sb = new StringBuilder();
        for (AccessibilityNodeInfo x : allNodes(n)) {
            if (x.getText() != null) sb.append(x.getText()).append(' ');
        }
        return sb.toString();
    }

    private boolean clickNode(AccessibilityNodeInfo n) {
        if (stopRequested || n == null || !n.isEnabled() || !n.isVisibleToUser() || targetRoot() == null)
            return false;
        AccessibilityNodeInfo cur = n;
        for (int i = 0; i < 6 && cur != null; i++) {
            if (cur.isClickable()) {
                if (!cur.isEnabled() || stopRequested) return false;
                if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
                break;
            }
            cur = cur.getParent();
        }
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (r.isEmpty()) return false;
        return tap(r.centerX(), r.centerY());
    }

    private String visibleDevices(String head) {
        AccessibilityNodeInfo root = targetRoot();
        if (root == null) return "";
        StringBuilder ids = new StringBuilder();
        for (AccessibilityNodeInfo n : allNodes(root)) {
            if (n.isVisibleToUser() && norm(n.getText()).startsWith(norm(head)))
                ids.append(norm(n.getText())).append('|');
        }
        return ids.toString();
    }

    private boolean scrollList(boolean forward) {
        AccessibilityNodeInfo root = targetRoot();
        if (root == null) return false;
        AccessibilityNodeInfo best = null;
        long bestArea = 0;
        for (AccessibilityNodeInfo n : allNodes(root)) {
            if (!n.isVisibleToUser() || !n.isScrollable()) continue;
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            long area = (long) r.width() * r.height();
            if (area > bestArea) {
                bestArea = area;
                best = n;
            }
        }
        return best != null && !stopRequested && best.performAction(forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
    }

    private void swipeList(boolean forward) {
        Rect s = screenRect();
        if (s == null) return;
        int x = s.centerX();
        int low = (int)(s.top + s.height() * 0.78), high = (int)(s.top + s.height() * 0.3);
        swipe(x, forward ? low : high, x, forward ? high : low, 350);
    }

    private Rect screenRect() {
        AccessibilityNodeInfo root = targetRoot();
        if (root == null) return null;
        Rect r = new Rect();
        root.getBoundsInScreen(r);
        return r.isEmpty() ? null : r;
    }

    // ---------------------------------------------------------------- 제스처

    private boolean tap(int x, int y) {
        Path p = new Path();
        p.moveTo(x, y);
        return gesture(new GestureDescription.StrokeDescription(p, 0, 60));
    }

    private boolean swipe(int x1, int y1, int x2, int y2, long ms) {
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        return gesture(new GestureDescription.StrokeDescription(p, 0, ms));
    }

    private boolean gesture(GestureDescription.StrokeDescription stroke) {
        if (stopRequested || targetRoot() == null) return false;
        GestureDescription g = new GestureDescription.Builder().addStroke(stroke).build();
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        boolean dispatched =
                dispatchGesture(
                        g,
                        new GestureResultCallback() {
                            @Override
                            public void onCompleted(GestureDescription gestureDescription) {
                                ok[0] = true;
                                latch.countDown();
                            }

                            @Override
                            public void onCancelled(GestureDescription gestureDescription) {
                                latch.countDown();
                            }
                        },
                        null);
        if (!dispatched) return false;
        try {
            latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        return ok[0];
    }

    // ---------------------------------------------------------------- 기타

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private void toast(final String msg) {
        main.post(
                () -> {
                    if (lastToast != null) lastToast.cancel();
                    lastToast = Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT);
                    lastToast.show();
                });
    }

    private void showInApp(String report, String dump) {
        if (report != null) MainActivity.lastReport = report;
        if (dump != null) MainActivity.lastDump = dump;
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        i.putExtra(MainActivity.EXTRA_SCROLL_BOTTOM, true);
        try {
            startActivity(i);
        } catch (Exception ignored) {
        }
    }
}
