package com.chanyuan.model;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** upcoming 不是展示用的假数据：每一次 next/tick 都必须按它兑现。 */
class RoomPlayPlanTest {
    @Test void bilingualCatalogLeavesPlayOrderIntact() {
        Room room = new Room("key", "1001", "测试", null);
        List<String> titles = List.of("简单爱", "Blue", "123", "白月光", "apple", "北京", "Jackpot", "Été");
        room.replaceSongs(titles.stream().map(t -> new Song(t, t, "", t, "mp3", 1, 1000, null)).toList());
        assertEquals(List.of("apple", "白月光", "北京", "Blue", "Été", "Jackpot", "简单爱", "123"),
                room.catalog().stream().map(Song::getTitle).toList());
        assertEquals("ABBBEJJ#", String.join("", room.catalog().stream().map(Song::getInitial).toList()));
        assertEquals(titles, room.songsCopy().stream().map(Song::getTitle).toList());
    }


    private static Room room(String... ids) {
        Room r = new Room("key", "1001", "测试房间", null);
        List<Song> songs = new ArrayList<>();
        for (String id : ids) {
            songs.add(new Song(id, "歌曲" + id, "歌手", id + ".mp3", "mp3", 1, 120_000, null));
        }
        r.replaceSongs(songs);
        r.addUser("listener", "听众");
        r.unfreeze(1_000);
        return r;
    }

    @SuppressWarnings("unchecked")
    private static List<String> upcoming(Room r) {
        return new ArrayList<>((List<String>) r.snapshot(System.currentTimeMillis()).get("upcoming"));
    }

    @SuppressWarnings("unchecked")
    private static List<String> rawQueue(Room r) {
        return new ArrayList<>((List<String>) r.snapshot(System.currentTimeMillis()).get("queue"));
    }

    private static void assertUniqueSet(List<String> expected, List<String> actual) {
        assertEquals(expected.size(), actual.size());
        assertEquals(new HashSet<>(expected), new HashSet<>(actual));
    }

    @Test void shufflePreviousRetracesActualSongsEvenAfterThreeSeconds() {
        Room r = room("A", "C", "D", "B");
        r.setMode(Room.MODE_SHUFFLE);
        r.playNext("B");
        r.next(2000, false);
        assertEquals("B", r.currentSong().getId());
        List<String> future = upcoming(r);
        r.next(3000, true);
        assertTrue(r.prev(9000));
        assertEquals("B", r.currentSong().getId());
        assertEquals(0, r.position(9000));
        assertTrue(r.prev(10000));
        assertEquals("A", r.currentSong().getId());
        r.next(11000, false);
        assertEquals("B", r.currentSong().getId());
        assertEquals(future, upcoming(r));
    }

    @Test void shufflePreviousSkipsRemovedAndRepeatedTracks() {
        Room r = room("A", "B", "C", "D");
        r.setMode(Room.MODE_SHUFFLE);
        r.playNow("C", 2000);
        r.playNow("B", 3000);
        r.playNow("B", 4000);
        r.replaceSongs(r.songsCopy().stream().filter(s -> !s.getId().equals("C")).toList());
        r.playNext("D");
        r.prev(5000);
        assertEquals("A", r.currentSong().getId());
        assertEquals("D", upcoming(r).get(0));
        r.prev(10000);
        assertEquals("A", r.currentSong().getId());
        assertEquals(0, r.position(10000));
    }

    @Test void shuffleBackConsumesPendingRequestForPreviousSong() {
        Room r = room("A", "B", "C", "D");
        r.setMode(Room.MODE_SHUFFLE);
        r.playNow("B", 2000);
        r.playNext("A");
        r.prev(3000);
        assertEquals("A", r.currentSong().getId());
        assertEquals("B", upcoming(r).get(0));
        assertFalse(upcoming(r).contains("A"));
    }

    @Test void shufflePreviousFollowsRandomRounds() {
        Room r = room("A", "B", "C", "D");
        r.setMode(Room.MODE_SHUFFLE);
        List<String> actual = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            actual.add(r.currentSong().getId());
            r.next(2000 + i, true);
        }
        Collections.reverse(actual);
        for (String id : actual) {
            assertTrue(r.prev(3000));
            assertEquals(id, r.currentSong().getId());
        }
    }

    @Test void loopPreviewMatchesEveryActualTransition() {
        Room r = room("A", "B", "C", "D");
        assertEquals(Arrays.asList("B", "C", "D"), upcoming(r));
        assertEquals(Arrays.asList("A", "B", "C", "D"), rawQueue(r));

        // 一圈之后回到开头；预告始终是“接下来”，不会把已经播过的当前曲放在第一行。
        String[] actual = {"B", "C", "D", "A", "B", "C", "D", "A"};
        for (String expected : actual) {
            String predicted = upcoming(r).get(0);
            assertEquals(expected, predicted);
            assertTrue(r.next(10_000, true));
            assertEquals(expected, r.currentSong().getId());
        }
    }

    @Test void singleAutoReplaysButManualSkipStillWorks() {
        Room r = room("A", "B", "C");
        assertTrue(r.setMode(Room.MODE_SINGLE));
        assertEquals(List.of("A"), upcoming(r));

        assertTrue(r.next(20_000, true));
        assertEquals("A", r.currentSong().getId());
        assertEquals(List.of("A"), upcoming(r));

        // 手动“下一首”不能困在同一首歌里；进入 B 后单曲循环对象变为 B。
        assertTrue(r.next(21_000, false));
        assertEquals("B", r.currentSong().getId());
        assertEquals(List.of("B"), upcoming(r));
        assertTrue(r.next(22_000, true));
        assertEquals("B", r.currentSong().getId());
        assertEquals(List.of("B"), upcoming(r));

        // “下一首播放”优先于单曲循环；兑现后继续单曲循环新的当前曲。
        assertTrue(r.playNext("C"));
        assertEquals(List.of("C"), upcoming(r));
        assertTrue(r.next(23_000, true));
        assertEquals("C", r.currentSong().getId());
        assertTrue(r.next(24_000, true));
        assertEquals("C", r.currentSong().getId());
        assertNull(r.snapshot(25_000).get("nextSongId"));
    }

    @Test void shuffleUsesOneFixedRoundAndConsumesItInOrder() {
        Room r = room("A", "B", "C", "D");
        assertTrue(r.setMode(Room.MODE_SHUFFLE));
        List<String> firstRound = upcoming(r);
        assertEquals(3, firstRound.size());
        assertUniqueSet(Arrays.asList("B", "C", "D"), firstRound);

        List<String> expected = new ArrayList<>(firstRound);
        expected.add("A"); // 本轮所有歌曲各出现一次，最后回到起点
        for (int i = 0; i < 4; i++) {
            assertEquals(expected.get(i), upcoming(r).get(0), "snapshot 预告不能在实际切歌时换签");
            assertTrue(r.next(30_000 + i, true));
            assertEquals(expected.get(i), r.currentSong().getId());
        }
        assertEquals(4, new HashSet<>(expected).size());
        assertEquals("A", expected.get(3));
        assertEquals(new HashSet<>(Arrays.asList("A", "B", "C", "D")), new HashSet<>(expected));

        // 新一轮仍然不重复上一首，且只包含其余歌曲。
        List<String> secondRound = upcoming(r);
        assertEquals(3, secondRound.size());
        assertUniqueSet(Arrays.asList("B", "C", "D"), secondRound);
        for (String predicted : secondRound) {
            assertEquals(predicted, upcoming(r).get(0));
            assertTrue(r.next(31_000, true));
            assertEquals(predicted, r.currentSong().getId());
        }
        // 预览的 N-1 首全部兑现后停在本轮最后一首，再切一次才回到本轮起点。
        assertEquals(secondRound.get(2), r.currentSong().getId());
        assertEquals("A", upcoming(r).get(0));
        assertTrue(r.next(32_000, true));
        assertEquals("A", r.currentSong().getId());
    }

    @Test void priorityNextIsFirstThenPlanContinuesInMode() {
        Room r = room("A", "B", "C", "D");
        assertTrue(r.playNext("C"));
        assertEquals(Arrays.asList("C", "D", "A", "B"), upcoming(r));
        assertTrue(r.next(40_000, true));
        assertEquals("C", r.currentSong().getId());
        assertEquals(Arrays.asList("D", "A", "B"), upcoming(r));
        for (String expected : Arrays.asList("D", "A", "B", "C")) {
            assertEquals(expected, upcoming(r).get(0));
            assertTrue(r.next(41_000, true));
            assertEquals(expected, r.currentSong().getId());
        }
    }

    @Test void priorityNextUnderShuffleStartsAFixedRoundAtThatSong() {
        Room r = room("A", "B", "C", "D");
        assertTrue(r.setMode(Room.MODE_SHUFFLE));
        assertTrue(r.playNext("C"));
        List<String> preview = upcoming(r);
        assertEquals(4, preview.size());
        assertEquals("C", preview.get(0));
        assertUniqueSet(Arrays.asList("A", "B", "D"), preview.subList(1, 4));

        List<String> expected = new ArrayList<>(preview);
        expected.add("C");
        assertEquals(5, expected.size());
        for (String song : expected) {
            assertEquals(song, upcoming(r).get(0));
            assertTrue(r.next(50_000, true));
            assertEquals(song, r.currentSong().getId());
        }
        assertEquals("C", r.currentSong().getId());
    }

    @Test void priorityNextInSingleModeAndBackToLoop() {
        Room r = room("A", "B", "C");
        assertTrue(r.playNext("C"));
        assertEquals(Arrays.asList("C", "A", "B"), upcoming(r));
        assertTrue(r.next(60_000, true));
        assertEquals("C", r.currentSong().getId());
        assertEquals(Arrays.asList("A", "B"), upcoming(r));

        assertTrue(r.setMode(Room.MODE_SINGLE));
        assertEquals(List.of("C"), upcoming(r));
        assertTrue(r.setMode(Room.MODE_LOOP));
        assertEquals(Arrays.asList("A", "B"), upcoming(r));
    }

    @Test void playNowJumpsAndKeepsRemainingOrderTruthful() {
        Room r = room("A", "B", "C", "D");
        assertTrue(r.playNow("D", 70_000));
        assertEquals("D", r.currentSong().getId());
        assertEquals(Arrays.asList("A", "B", "C"), upcoming(r));
        for (String expected : Arrays.asList("A", "B", "C", "D")) {
            assertEquals(expected, upcoming(r).get(0));
            assertTrue(r.next(71_000, true));
            assertEquals(expected, r.currentSong().getId());
        }
    }

    @Test void reorderResetAndLibraryChangesRebuildForSameCurrentSong() {
        Room r = room("A", "B", "C", "D");
        assertTrue(r.reorder(Arrays.asList("A", "C", "B", "D")));
        assertEquals(Arrays.asList("C", "B", "D"), upcoming(r));
        assertTrue(r.next(80_000, true));
        assertEquals("C", r.currentSong().getId());
        assertEquals(Arrays.asList("B", "D", "A"), upcoming(r));

        assertTrue(r.resetOrder());
        assertEquals("C", r.currentSong().getId());
        assertEquals(Arrays.asList("D", "A", "B"), upcoming(r));

        List<Song> more = new ArrayList<>(r.songsCopy());
        more.add(new Song("E", "歌曲E", "歌手", "E.mp3", "mp3", 1, 120_000, null));
        r.replaceSongs(more);
        assertEquals("C", r.currentSong().getId());
        // 新加入的 E 追加在原队列尾部；当前 C 之后仍按顺序走到 D、E、A、B。
        assertEquals(Arrays.asList("D", "E", "A", "B"), upcoming(r));
    }

    @Test void reorderUpcomingInLoopRepositionsWhatActuallyPlaysNext() {
        Room r = room("A", "B", "C", "D");
        assertTrue(r.reorderUpcoming(Arrays.asList("D", "B", "C")));
        assertEquals(Arrays.asList("D", "B", "C"), upcoming(r));
        assertEquals(Arrays.asList("A", "D", "B", "C"), rawQueue(r));
        assertEquals("A", r.currentSong().getId());

        for (String expected : Arrays.asList("D", "B", "C", "A")) {
            assertEquals(expected, upcoming(r).get(0), "调整后的预告就是实际切歌顺序");
            assertTrue(r.next(100_000, true));
            assertEquals(expected, r.currentSong().getId());
        }
        assertEquals(Arrays.asList("D", "B", "C"), upcoming(r));

        assertFalse(r.reorderUpcoming(Arrays.asList("D", "B", "C")), "顺序没变不算调整");
        assertFalse(r.reorderUpcoming(Arrays.asList("D", "B")));
        assertFalse(r.reorderUpcoming(Arrays.asList("D", "B", "B")));
        assertFalse(r.reorderUpcoming(Arrays.asList("D", "B", "X")));
        assertEquals(Arrays.asList("D", "B", "C"), upcoming(r), "非法重排不能破坏预告");
    }

    @Test void reorderUpcomingInLoopWithPriorityTurnsPermutationIntoTheNextCycle() {
        Room r = room("A", "B", "C", "D");
        assertTrue(r.playNext("C"));
        assertEquals(Arrays.asList("C", "D", "A", "B"), upcoming(r));
        assertTrue(r.reorderUpcoming(Arrays.asList("D", "A", "C", "B")));
        assertEquals(Arrays.asList("D", "A", "C", "B"), upcoming(r));
        assertEquals("A", r.currentSong().getId());

        for (String expected : Arrays.asList("D", "A", "C", "B", "D", "A")) {
            assertEquals(expected, upcoming(r).get(0));
            assertTrue(r.next(101_000, true));
            assertEquals(expected, r.currentSong().getId());
        }
        assertEquals(Arrays.asList("C", "B", "D"), upcoming(r));
    }

    @Test void reorderUpcomingInShuffleOnlyRewritesTheFixedRound() {
        Room r = room("A", "B", "C", "D");
        assertTrue(r.setMode(Room.MODE_SHUFFLE));
        List<String> reversed = upcoming(r);
        Collections.reverse(reversed);
        assertTrue(r.reorderUpcoming(reversed));
        assertEquals(reversed, upcoming(r));
        assertEquals("A", r.currentSong().getId());

        for (String expected : reversed) {
            assertEquals(expected, upcoming(r).get(0));
            assertTrue(r.next(102_000, true));
            assertEquals(expected, r.currentSong().getId());
        }
        // 本轮固定顺序兑现完仍回到起点，下一轮重新随机但必须完整覆盖其余歌曲。
        assertEquals("A", upcoming(r).get(0));
        assertTrue(r.next(103_000, true));
        assertEquals("A", r.currentSong().getId());
        List<String> nextRound = upcoming(r);
        assertEquals(3, nextRound.size());
        assertUniqueSet(Arrays.asList("B", "C", "D"), nextRound);
        for (String expected : nextRound) {
            assertEquals(expected, upcoming(r).get(0));
            assertTrue(r.next(104_000, true));
            assertEquals(expected, r.currentSong().getId());
        }
        assertEquals("A", upcoming(r).get(0));
    }

    @Test void reorderUpcomingInShuffleWithPriorityRebuildsRoundFromNewFirstSong() {
        Room r = room("A", "B", "C", "D");
        assertTrue(r.setMode(Room.MODE_SHUFFLE));
        assertTrue(r.playNext("C"));
        assertEquals("C", upcoming(r).get(0));
        List<String> desired = Arrays.asList("B", "D", "C", "A");
        assertTrue(r.reorderUpcoming(desired));
        assertEquals(desired, upcoming(r));

        for (int i = 0; i < desired.size(); i++) {
            assertEquals(desired.get(i), upcoming(r).get(0));
            assertTrue(r.next(105_000 + i, true));
            assertEquals(desired.get(i), r.currentSong().getId());
        }
        assertEquals("A", r.currentSong().getId());
        List<String> nextRound = upcoming(r);
        assertEquals(3, nextRound.size());
        assertUniqueSet(Arrays.asList("B", "C", "D"), nextRound);
    }

    @Test void reorderUpcomingIsRejectedWhenSingleModeHasNothingToReorder() {
        Room r = room("A", "B", "C");
        assertTrue(r.setMode(Room.MODE_SINGLE));
        assertFalse(r.reorderUpcoming(Arrays.asList("A")));
        assertFalse(r.reorderUpcoming(Arrays.asList("A", "B")));
        assertEquals(List.of("A"), upcoming(r));
        assertEquals(Arrays.asList("A", "B", "C"), rawQueue(r));
    }

    @Test void emptyAndOneSongRoomsStaySafe() {
        Room empty = room();
        assertTrue(upcoming(empty).isEmpty());
        assertFalse(empty.next(90_000, true));

        Room one = room("Solo");
        assertEquals(List.of("Solo"), upcoming(one));
        assertTrue(one.next(91_000, true));
        assertEquals("Solo", one.currentSong().getId());
        assertTrue(one.setMode(Room.MODE_SINGLE));
        assertEquals(List.of("Solo"), upcoming(one));
        assertTrue(one.setMode(Room.MODE_SHUFFLE));
        assertEquals(List.of("Solo"), upcoming(one));
        assertTrue(one.next(92_000, true));
        assertEquals("Solo", one.currentSong().getId());
        assertEquals(List.of("Solo"), upcoming(one));
    }

    @Test void reconnectGraceKeepsPlayingAndUnfreezesUntilDeadline() {
        Room r = room("A", "B");
        assertEquals("A", r.currentSong().getId());
        r.removeUser("listener");
        r.beginReconnectGrace();

        // 最后一人意外掉线后，宽限期内仍按原进度推进，并自然切到下一首。
        assertFalse(r.isFrozen());
        assertTrue(r.tick(121_000));
        assertEquals("B", r.currentSong().getId());
        assertEquals(Boolean.TRUE, r.snapshot(122_000).get("playing"));

        // 在宽限期内重连：继续沿用当前状态，不需要客户端手动点播放。
        r.addUser("listener-again", "听众");
        r.endReconnectGrace();
        assertFalse(r.isFrozen());
        assertEquals(Boolean.TRUE, r.snapshot(123_000).get("playing"));
        assertEquals(List.of("A"), upcoming(r));

        // 宽限到期后不再有隐藏听众维持播放，冻结后定时推进也不会再自动切歌。
        r.removeUser("listener-again");
        r.endReconnectGrace();
        assertFalse(r.tick(124_000));
        r.freeze(125_000);
        assertTrue(r.isFrozen());
        assertEquals(Boolean.FALSE, r.snapshot(125_000).get("playing"));
        assertFalse(r.tick(126_000));
        assertEquals("B", r.currentSong().getId());
    }
}
