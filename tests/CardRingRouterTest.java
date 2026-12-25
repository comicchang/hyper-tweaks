package com.ooxxcc.hypertweaks.nfc;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 纯 JVM 行为测试：验证门禁卡类型过滤、N 卡循环路由、激活记录解析与防乒乓回弹状态机。
 */
public class CardRingRouterTest {

    public static void main(String[] args) {
        testDoorCardFilter();
        testTwoCardCycle();
        testMultiCardCycle();
        testNonRingCardSkippedOnAutoAndJumpsOnManual();
        testLegacyMigrationAndInvalidCardPruning();
        testTimingClamps();
        testActivateRecordParsing();
        testHoldCardDuringLongAndPulsedContact();
        testExplicitRemoveSwitchesOnceAndReenterNextCard();
        testReenterAtTimeoutAbortsSwitch();
        testPostSwitchBounceBlockedNoPingPong();
        testRealFastReswipeAfterSwitchStillCycles();
        testSwitchingStateIgnoresTransientAndAttachesIfInField();
        testCooldownPreventsDoubleSwitch();
        testSeqDedupAndSenderRestartReset();
        testColdStartRfOffAndStrayRfOff();
        testResetCancelsPendingRemoval();
        System.out.println("ALL 17 TESTS PASSED");
    }

    private static void testDoorCardFilter() {
        assertTrue(CardRingRouter.isDoorAccessCard("MIFARE_ENTRANCE", "A0000001"), "MIFARE door card must pass");
        assertTrue(CardRingRouter.isDoorAccessCard("", "A0000002"), "empty cardType from getMifareCards must pass");
        assertFalse(CardRingRouter.isDoorAccessCard("TRANSIT", "A0000003"), "transit card must be rejected");
        assertFalse(CardRingRouter.isDoorAccessCard("BANK_UNIONPAY", "A0000004"), "bank card must be rejected");
        assertFalse(CardRingRouter.isDoorAccessCard("CAR_KEY", "A0000005"), "car key must be rejected");
        assertFalse(CardRingRouter.isDoorAccessCard("EID", "A0000006"), "eID must be rejected");
        assertFalse(CardRingRouter.isDoorAccessCard("CITY_UCC", "A0000007"), "city transit must be rejected");
        assertFalse(CardRingRouter.isDoorAccessCard("SIM_PAY", "A0000008"), "payment card must be rejected");
        assertFalse(CardRingRouter.isDoorAccessCard("交通卡", "A0000009"), "Chinese transit must be rejected");
        assertFalse(CardRingRouter.isDoorAccessCard("MIFARE_ENTRANCE", "  "), "blank AID must be rejected");
    }

    private static void testTwoCardCycle() {
        List<String> ring = Arrays.asList("AID_A", "AID_B");
        assertEq("AID_B", CardRingRouter.resolveNext(ring, "AID_A", false), "A -> B");
        assertEq("AID_A", CardRingRouter.resolveNext(ring, "AID_B", false), "B -> A");
    }

    private static void testMultiCardCycle() {
        List<String> ring = Arrays.asList("AID_1", "AID_2", "AID_3", "AID_4");
        assertEq("AID_2", CardRingRouter.resolveNext(ring, "AID_1", false), "1 -> 2");
        assertEq("AID_3", CardRingRouter.resolveNext(ring, "AID_2", false), "2 -> 3");
        assertEq("AID_4", CardRingRouter.resolveNext(ring, "AID_3", false), "3 -> 4");
        assertEq("AID_1", CardRingRouter.resolveNext(ring, "AID_4", false), "4 -> 1 wrap");
    }

    private static void testNonRingCardSkippedOnAutoAndJumpsOnManual() {
        List<String> ring = Arrays.asList("AID_1", "AID_2", "AID_3");
        assertEq(null, CardRingRouter.resolveNext(ring, "BUS_CARD", false), "auto must skip non-ring card");
        assertEq("AID_1", CardRingRouter.resolveNext(ring, "BUS_CARD", true), "manual jumps to first door card");
        assertEq(null, CardRingRouter.resolveNext(Collections.singletonList("AID_1"), "AID_1", false), "ring < 2 disabled");
    }

    private static void testLegacyMigrationAndInvalidCardPruning() {
        List<String> migrated = CardRingRouter.parseRing("", "OLD_A", "OLD_B");
        assertEq(Arrays.asList("OLD_A", "OLD_B"), migrated, "legacy A/B migrates cleanly");
        List<String> dedup = CardRingRouter.parseRing("C1, C2, C1, C3", "OLD_A", "OLD_B");
        assertEq(Arrays.asList("C1", "C2", "C3"), dedup, "dedup preserves order");
        Set<String> valid = new HashSet<>(Arrays.asList("C1", "C3"));
        assertEq(Arrays.asList("C1", "C3"), CardRingRouter.retainValidDoorCards(dedup, valid), "prune removed door cards");
    }

    private static void testTimingClamps() {
        assertEq(350, CardRingRouter.DEFAULT_REMOVE_CONFIRM_MS, "default remove confirm is 350ms");
        assertEq(150, CardRingRouter.clampRemoveConfirmMs(50), "remove confirm lower clamp");
        assertEq(350, CardRingRouter.clampRemoveConfirmMs(350), "remove confirm 350ms kept");
        assertEq(3000, CardRingRouter.clampRemoveConfirmMs(9999), "remove confirm upper clamp");
        assertEq(900, CardRingRouter.DEFAULT_COOLDOWN_MS, "default cooldown is 900ms");
        assertEq(300, CardRingRouter.clampCooldownMs(10), "cooldown lower clamp");
        assertEq(10000, CardRingRouter.clampCooldownMs(99999), "cooldown upper clamp");
    }

    private static void testActivateRecordParsing() {
        String raw = "5849414F4D49000001,MIFARE_ENTRANCE,1798179640668";
        assertEq("5849414F4D49000001", CardRingRouter.parseActivateRecordAid(raw), "parse aid from secure record");
        assertEq(1798179640668L, CardRingRouter.parseActivateRecordTimestamp(raw), "parse timestamp from secure record");
        assertEq("", CardRingRouter.parseActivateRecordAid(null), "null record safe");
        assertEq("", CardRingRouter.parseActivateRecordAid("   "), "blank record safe");
        assertEq("ONLY_AID", CardRingRouter.parseActivateRecordAid("ONLY_AID"), "single-token fallback safe");
        assertEq(0L, CardRingRouter.parseActivateRecordTimestamp("ONLY_AID,MIFARE,bad"), "invalid timestamp returns 0");
    }

    private static void testHoldCardDuringLongAndPulsedContact() {
        CardRingRouter.ContactSwitchStateMachine sm = new CardRingRouter.ContactSwitchStateMachine();
        assertEq(CardRingRouter.ContactSwitchStateMachine.OnFieldOnAction.ENTER_CONTACT,
                sm.onFieldOn(1000L), "enter contact");
        assertEq(CardRingRouter.ContactSwitchStateMachine.State.IN_CONTACT, sm.getState(), "state IN_CONTACT");

        // 模拟脉冲读卡器：关场间隙 200ms < 350ms，多脉冲合并为同一次接触不中途切卡
        CardRingRouter.ContactSwitchStateMachine.RemovalSchedule s1 = sm.onFieldOff(1160L, 160L, 350);
        assertTrue(s1.shouldSchedule, "off #1 schedules confirm");
        assertEq(CardRingRouter.ContactSwitchStateMachine.OnFieldOnAction.RESUME_CONTACT_CANCEL_REMOVAL,
                sm.onFieldOn(1360L), "pulse #2 cancels removal");
        assertEq(CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.IGNORE,
                sm.onRemovalTimeout(s1.token, 1510L, true, 900).outcome, "stale token #1 ignored");

        CardRingRouter.ContactSwitchStateMachine.RemovalSchedule s2 = sm.onFieldOff(1520L, 160L, 350);
        assertEq(CardRingRouter.ContactSwitchStateMachine.OnFieldOnAction.RESUME_CONTACT_CANCEL_REMOVAL,
                sm.onFieldOn(1720L), "pulse #3 cancels removal");
        assertEq(CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.IGNORE,
                sm.onRemovalTimeout(s2.token, 1870L, false, 900).outcome, "stale token #2 ignored");

        assertEq(CardRingRouter.ContactSwitchStateMachine.State.IN_CONTACT, sm.getState(), "still locked on same card");
        assertEq(3, sm.getPulseCount(), "3 pulses merged into single contact");
    }

    private static void testExplicitRemoveSwitchesOnceAndReenterNextCard() {
        CardRingRouter.ContactSwitchStateMachine sm = new CardRingRouter.ContactSwitchStateMachine();
        sm.onFieldOn(1000L);
        sm.onFieldOff(1500L, 500L, 350);
        sm.onFieldOn(1700L);
        CardRingRouter.ContactSwitchStateMachine.RemovalSchedule sFinal = sm.onFieldOff(2200L, 500L, 350);
        assertTrue(sFinal.shouldSchedule, "final RF_OFF schedules removal");
        assertEq(350, sFinal.delayMs, "confirm delay 350ms");

        CardRingRouter.ContactSwitchStateMachine.TimeoutDecision d =
                sm.onRemovalTimeout(sFinal.token, 2550L, false, 900);
        assertEq(CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.SWITCH_NEXT, d.outcome, "switch after explicit remove");
        assertEq(1200L, d.contactSpanMs, "merged contact span");
        assertEq(2, d.pulseCount, "merged pulse count");

        sm.beginSwitch();
        assertEq(CardRingRouter.ContactSwitchStateMachine.State.SWITCHING, sm.getState(), "in SWITCHING state");
        sm.finishSwitch(2980L, true, false);
        assertEq(CardRingRouter.ContactSwitchStateMachine.State.IDLE, sm.getState(), "back to IDLE after switch");

        assertEq(CardRingRouter.ContactSwitchStateMachine.OnFieldOnAction.ENTER_CONTACT,
                sm.onFieldOn(3600L), "re-enter starts fresh contact");
        assertEq(1, sm.getPulseCount(), "fresh pulse count");
    }

    private static void testReenterAtTimeoutAbortsSwitch() {
        CardRingRouter.ContactSwitchStateMachine sm = new CardRingRouter.ContactSwitchStateMachine();
        sm.onFieldOn(1000L);
        CardRingRouter.ContactSwitchStateMachine.RemovalSchedule sched = sm.onFieldOff(1400L, 400L, 350);
        CardRingRouter.ContactSwitchStateMachine.TimeoutDecision d =
                sm.onRemovalTimeout(sched.token, 1750L, true, 900);
        assertEq(CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.ABORT_REENTERED, d.outcome, "abort when back in field");
        assertEq(CardRingRouter.ContactSwitchStateMachine.State.IN_CONTACT, sm.getState(), "back to IN_CONTACT");
    }

    /**
     * 回归测试：复现真机 06:20 日志中的乒乓反切场景——
     * 切卡落盘完成刚过 80ms 就冒出一个持续 276ms、1 脉冲的射频重配回弹，
     * 即使加上 650ms confirm 超过了 900ms 冷却，也必须被 SKIP_POST_SWITCH_BOUNCE 拦截，绝不反切回上一张卡。
     */
    private static void testPostSwitchBounceBlockedNoPingPong() {
        CardRingRouter.ContactSwitchStateMachine sm = new CardRingRouter.ContactSwitchStateMachine();
        sm.onFieldOn(1000L);
        CardRingRouter.ContactSwitchStateMachine.RemovalSchedule s1 = sm.onFieldOff(2920L, 160L, 650);
        assertEq(CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.SWITCH_NEXT,
                sm.onRemovalTimeout(s1.token, 3570L, false, 900).outcome, "first switch ok");
        sm.beginSwitch();
        // SE 切卡落盘耗时 430ms，于 4000ms 完成
        sm.finishSwitch(4000L, true, false);

        // 切卡刚完成 80ms 后出现单脉冲 276ms 回弹，再等 650ms confirm 时已过去 1006ms (>900ms cooldown)
        sm.onFieldOn(4080L);
        CardRingRouter.ContactSwitchStateMachine.RemovalSchedule bounce = sm.onFieldOff(4356L, 276L, 650);
        CardRingRouter.ContactSwitchStateMachine.TimeoutDecision d =
                sm.onRemovalTimeout(bounce.token, 5006L, false, 900);
        assertEq(CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.SKIP_POST_SWITCH_BOUNCE,
                d.outcome, "post-switch single-pulse bounce must never ping-pong back");
    }

    /**
     * 回归测试：用户收到切卡落盘震动后立刻放回读卡器刷第二张卡（场景 A：贴靠 >= 400ms；场景 B：间隔 >= 450ms 快刷），
     * 均应正常识别为真实刷卡并在拿开后切回下一张。
     */
    private static void testRealFastReswipeAfterSwitchStillCycles() {
        CardRingRouter.ContactSwitchStateMachine sm = new CardRingRouter.ContactSwitchStateMachine();
        sm.beginSwitch();
        sm.finishSwitch(5000L, true, false);

        // 场景 A：震动后仅 250ms 就贴回读卡器，真实贴了 650ms 刷卡后拿开 -> 必须放行切下一张
        sm.onFieldOn(5250L);
        CardRingRouter.ContactSwitchStateMachine.RemovalSchedule sA = sm.onFieldOff(5900L, 650L, 350);
        assertEq(CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.SWITCH_NEXT,
                sm.onRemovalTimeout(sA.token, 6250L, false, 900).outcome, "real swipe lasting 650ms must cycle");
        sm.beginSwitch();
        sm.finishSwitch(6680L, true, false);

        // 场景 B：震动后 500ms 才贴回，快刷 250ms 后拿开 -> 超过 450ms 静默窗且总间隔 > 900ms，必须放行
        sm.onFieldOn(7180L);
        CardRingRouter.ContactSwitchStateMachine.RemovalSchedule sB = sm.onFieldOff(7430L, 250L, 350);
        assertEq(CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.SWITCH_NEXT,
                sm.onRemovalTimeout(sB.token, 7780L, false, 900).outcome, "fast swipe after settle window must cycle");
    }

    private static void testSwitchingStateIgnoresTransientAndAttachesIfInField() {
        CardRingRouter.ContactSwitchStateMachine sm = new CardRingRouter.ContactSwitchStateMachine();
        sm.beginSwitch();
        // 切卡进行中收到 RF_ON / RF_OFF 必须被隔离
        assertEq(CardRingRouter.ContactSwitchStateMachine.OnFieldOnAction.IGNORED_WHILE_SWITCHING,
                sm.onFieldOn(2000L), "RF_ON ignored during SWITCHING");
        assertFalse(sm.onFieldOff(2150L, 150L, 350).shouldSchedule, "RF_OFF ignored during SWITCHING");

        // 若 SE 落盘瞬间手机已真实贴在读卡器上，平滑进入 IN_CONTACT；持续刷 700ms 后拿开可正常触发下一轮切卡
        sm.finishSwitch(2400L, true, true);
        assertEq(CardRingRouter.ContactSwitchStateMachine.State.IN_CONTACT, sm.getState(), "attached when in field");
        CardRingRouter.ContactSwitchStateMachine.RemovalSchedule s = sm.onFieldOff(3100L, 700L, 350);
        assertTrue(s.shouldSchedule, "attached real swipe schedules removal");
        assertEq(CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.SWITCH_NEXT,
                sm.onRemovalTimeout(s.token, 3450L, false, 900).outcome, "attached real swipe switches cleanly");
    }

    private static void testCooldownPreventsDoubleSwitch() {
        CardRingRouter.ContactSwitchStateMachine sm = new CardRingRouter.ContactSwitchStateMachine();
        sm.onFieldOn(1000L);
        CardRingRouter.ContactSwitchStateMachine.RemovalSchedule s1 = sm.onFieldOff(1300L, 300L, 200);
        assertEq(CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.SWITCH_NEXT,
                sm.onRemovalTimeout(s1.token, 1500L, false, 900).outcome, "first switch ok");
        sm.markSwitchCommitted(1500L);

        // 切卡后 460ms 开始、但总时间仍落在 900ms 冷却期内，触发 SKIP_COOLDOWN
        sm.onFieldOn(1960L);
        CardRingRouter.ContactSwitchStateMachine.RemovalSchedule s2 = sm.onFieldOff(2060L, 100L, 200);
        assertEq(CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.SKIP_COOLDOWN,
                sm.onRemovalTimeout(s2.token, 2260L, false, 900).outcome, "second switch blocked by cooldown");
    }

    private static void testSeqDedupAndSenderRestartReset() {
        CardRingRouter.ContactSwitchStateMachine sm = new CardRingRouter.ContactSwitchStateMachine();
        assertTrue(sm.acceptRfSeq(100L, 1L), "seq 1 accepted");
        assertFalse(sm.acceptRfSeq(100L, 1L), "duplicate seq 1 rejected");
        assertTrue(sm.acceptRfSeq(100L, 2L), "seq 2 accepted");
        assertFalse(sm.acceptRfSeq(100L, 1L), "out-of-order stale seq 1 rejected");
        assertTrue(sm.acceptRfSeq(200L, 1L), "new sender resets seq watermark");
        assertFalse(sm.acceptRfSeq(200L, 1L), "duplicate on new sender rejected");
    }

    private static void testColdStartRfOffAndStrayRfOff() {
        CardRingRouter.ContactSwitchStateMachine sm = new CardRingRouter.ContactSwitchStateMachine();
        assertFalse(sm.onFieldOff(1000L, -1L, 350).shouldSchedule, "stray RF_OFF ignored");
        assertFalse(sm.onFieldOff(1000L, 0L, 350).shouldSchedule, "zero duration stray RF_OFF ignored");

        CardRingRouter.ContactSwitchStateMachine.RemovalSchedule sched = sm.onFieldOff(2000L, 320L, 350);
        assertTrue(sched.shouldSchedule, "cold-start RF_OFF with duration schedules removal");
        CardRingRouter.ContactSwitchStateMachine.TimeoutDecision d =
                sm.onRemovalTimeout(sched.token, 2350L, false, 900);
        assertEq(CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.SWITCH_NEXT, d.outcome, "cold-start switches cleanly");
        assertEq(320L, d.contactSpanMs, "cold-start span reconstructed from duration");

        // 切卡完成后收到一条起始时间早于切卡完成时刻的冷启动补发 RF_OFF，必须丢弃
        sm.finishSwitch(2800L, true, false);
        assertFalse(sm.onFieldOff(2950L, 320L, 350).shouldSchedule, "stale cold-start RF_OFF before lastSwitch ignored");
    }

    private static void testResetCancelsPendingRemoval() {
        CardRingRouter.ContactSwitchStateMachine sm = new CardRingRouter.ContactSwitchStateMachine();
        sm.onFieldOn(1000L);
        CardRingRouter.ContactSwitchStateMachine.RemovalSchedule sched = sm.onFieldOff(1500L, 500L, 350);
        sm.resetSession();
        assertEq(CardRingRouter.ContactSwitchStateMachine.State.IDLE, sm.getState(), "reset returns to IDLE");
        assertEq(CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.IGNORE,
                sm.onRemovalTimeout(sched.token, 1850L, false, 900).outcome, "reset invalidates pending removal");
    }

    private static void assertEq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(msg + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void assertFalse(boolean cond, String msg) {
        if (cond) throw new AssertionError(msg);
    }
}
