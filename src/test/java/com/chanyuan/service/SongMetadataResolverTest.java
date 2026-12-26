package com.chanyuan.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SongMetadataResolverTest {
    private static SongMetadataResolver.Input plain(String name) {
        return new SongMetadataResolver.Input(name, "", "");
    }

    @Test
    void defaultsToTitleThenArtistForThisLibrary() {
        List<SongMetadataResolver.Resolved> result = SongMetadataResolver.resolve(List.of(
                plain("All We Have Is Now - The Flaming Lips"),
                plain("Brighter! - Cass McCombs,Karen Black"),
                plain("7 Years - Lukas Graham")));
        assertEquals(new SongMetadataResolver.Resolved("All We Have Is Now", "The Flaming Lips"), result.get(0));
        assertEquals("Brighter!", result.get(1).title());
        assertEquals("Cass McCombs,Karen Black", result.get(1).artist());
        assertEquals("7 Years", result.get(2).title());
        assertEquals("Lukas Graham", result.get(2).artist());
    }

    @Test
    void repeatedArtistSideDetectsTitleFirst() {
        List<SongMetadataResolver.Resolved> result = SongMetadataResolver.resolve(List.of(
                plain("01. 夢灯籠 - RADWIMPS"),
                plain("02. 三葉の通学 - RADWIMPS"),
                plain("03. 糸守高校 - RADWIMPS")));
        assertEquals(new SongMetadataResolver.Resolved("夢灯籠", "RADWIMPS"), result.get(0));
        assertEquals(new SongMetadataResolver.Resolved("三葉の通学", "RADWIMPS"), result.get(1));
        assertEquals("糸守高校", result.get(2).title());
    }

    @Test
    void repeatedArtistSideDetectsArtistFirst() {
        List<SongMetadataResolver.Resolved> result = SongMetadataResolver.resolve(List.of(
                plain("周杰伦 - 晴天"),
                plain("周杰伦 - 七里香"),
                plain("周杰伦 - 搁浅")));
        assertEquals(new SongMetadataResolver.Resolved("晴天", "周杰伦"), result.get(0));
        assertEquals(new SongMetadataResolver.Resolved("搁浅", "周杰伦"), result.get(2));
    }

    @Test
    void embeddedTagsBeatOppositeFilenameConvention() {
        List<SongMetadataResolver.Resolved> result = SongMetadataResolver.resolve(List.of(
                new SongMetadataResolver.Input("Andrew Jeremy - Come Closer", "Come Closer", "Andrew Jeremy"),
                new SongMetadataResolver.Input("Artist - Another Title", "Another Title", "Artist")));
        assertEquals(new SongMetadataResolver.Resolved("Come Closer", "Andrew Jeremy"), result.get(0));
        assertEquals(new SongMetadataResolver.Resolved("Another Title", "Artist"), result.get(1));
    }

    @Test
    void embeddedTagsAreUsedVerbatimWhenNoFilenameSeparatorExists() {
        List<SongMetadataResolver.Resolved> result = SongMetadataResolver.resolve(List.of(
                new SongMetadataResolver.Input("track01", "Come Closer", "Andrew Jeremy")));
        assertEquals(new SongMetadataResolver.Resolved("Come Closer", "Andrew Jeremy"), result.get(0));
    }

    @Test
    void keepsDashesInsideTheTitleOrArtist() {
        List<SongMetadataResolver.Resolved> titleFirst = SongMetadataResolver.resolve(List.of(
                plain("Love Me - Again - Artist")));
        assertEquals("Love Me - Again", titleFirst.get(0).title());
        assertEquals("Artist", titleFirst.get(0).artist());

        List<SongMetadataResolver.Resolved> artistFirst = SongMetadataResolver.resolve(List.of(
                plain("Jay-Z - Song - Remix"),
                plain("Jay-Z - Other Song")));
        assertEquals("Song - Remix", artistFirst.get(0).title());
        assertEquals("Jay-Z", artistFirst.get(0).artist());
    }

    @Test
    void recognisesExplicitBracketTitle() {
        List<SongMetadataResolver.Resolved> result = SongMetadataResolver.resolve(List.of(
                plain("周杰伦《晴天》")));
        assertEquals(new SongMetadataResolver.Resolved("晴天", "周杰伦"), result.get(0));
    }

    @Test
    void fallsBackToLibraryForUntaggedSingleToken() {
        List<SongMetadataResolver.Resolved> result = SongMetadataResolver.resolve(List.of(plain("intro")));
        assertEquals(new SongMetadataResolver.Resolved("intro", "本地曲库"), result.get(0));
    }

    @Test
    void handlesCompactNetEaseStyleNamesWithTrackIdsAndUnderscores() {
        List<SongMetadataResolver.Resolved> result = SongMetadataResolver.resolve(List.of(
                plain("Believer-Imagine_Dragons-20671173"),
                plain("7_Years-Lukas_Graham-6952280"),
                plain("外婆的澎湖湾(DJ_House版)-卓依婷-195114215"),
                plain("Shut_up_My_Moms_Calling(Sped_Up)-Hotel_Ugly-239102908")));
        assertEquals(new SongMetadataResolver.Resolved("Believer", "Imagine Dragons"), result.get(0));
        assertEquals(new SongMetadataResolver.Resolved("7 Years", "Lukas Graham"), result.get(1));
        assertEquals(new SongMetadataResolver.Resolved("外婆的澎湖湾(DJ House版)", "卓依婷"), result.get(2));
        assertEquals(new SongMetadataResolver.Resolved("Shut up My Moms Calling(Sped Up)", "Hotel Ugly"),
                result.get(3));
    }

    @Test
    void handlesCompactTitleThenMultipleArtistsWithoutTrackId() {
        List<SongMetadataResolver.Resolved> result = SongMetadataResolver.resolve(List.of(
                plain("Next World-牛奶咖啡-仙羽"),
                plain("Big Enough-Kirin J Callinan-Alex Cameron-Molly Lewis-Jimmy Barnes"),
                plain("11-队长-黄礼格"),
                plain("Cake-Capper-NINEONE#")));
        assertEquals(new SongMetadataResolver.Resolved("Next World", "牛奶咖啡 / 仙羽"), result.get(0));
        assertEquals("Big Enough", result.get(1).title());
        assertEquals("Kirin J Callinan / Alex Cameron / Molly Lewis / Jimmy Barnes", result.get(1).artist());
        assertEquals(new SongMetadataResolver.Resolved("11", "队长 / 黄礼格"), result.get(2));
        assertEquals(new SongMetadataResolver.Resolved("Cake", "Capper / NINEONE#"), result.get(3));
    }

    @Test
    void recognisesCacheTimestampsWithoutEatingTheSongTitle() {
        List<SongMetadataResolver.Resolved> result = SongMetadataResolver.resolve(List.of(
                plain("Cold Blood (Sped Up)_14-17-07"),
                plain("Doopravdy_14-14-50"),
                plain("GANGSTER-Opr（Low Speed）_17-22-37")));
        assertEquals(new SongMetadataResolver.Resolved("Cold Blood (Sped Up)", "本地曲库"), result.get(0));
        assertEquals(new SongMetadataResolver.Resolved("Doopravdy", "本地曲库"), result.get(1));
        assertEquals(new SongMetadataResolver.Resolved("GANGSTER", "Opr（Low Speed）"), result.get(2));
    }

    @Test
    void repairsLegacyGbkTagsAndCleansTrailingSeparators() {
        List<SongMetadataResolver.Resolved> result = SongMetadataResolver.resolve(List.of(
                new SongMetadataResolver.Input("一万个舍不得-庄心妍_祁隆-3277957",
                        "一万个舍不得", "×¯ÐÄåû&ÆîÂ¡"),
                new SongMetadataResolver.Input("外面的世界-齐秦-110828",
                        "ÍâÃæµÄÊÀ½ç", "ÆëÇØ"),
                new SongMetadataResolver.Input("Next World-牛奶咖啡-仙羽", "Next World / ", ""),
                new SongMetadataResolver.Input("TheFatRat - Don't Stop (TheFatRat Remix)",
                        "Don't Stop (TheFatRat Remix)", "TheFatRat")));
        assertEquals(new SongMetadataResolver.Resolved("一万个舍不得", "庄心妍&祁隆"), result.get(0));
        assertEquals(new SongMetadataResolver.Resolved("外面的世界", "齐秦"), result.get(1));
        assertEquals(new SongMetadataResolver.Resolved("Next World", "牛奶咖啡 / 仙羽"), result.get(2));
        assertEquals(new SongMetadataResolver.Resolved("Don't Stop (TheFatRat Remix)", "TheFatRat"),
                result.get(3));
    }

    @Test
    void partialTitleTagResolvesTheDirectionOfASpacedFilename() {
        List<SongMetadataResolver.Resolved> result = SongMetadataResolver.resolve(List.of(
                new SongMetadataResolver.Input("Eyes dont lie - CloudiLiii", "Eyes dont lie", ""),
                new SongMetadataResolver.Input("雨爱 - 杨丞琳", "", ""),
                new SongMetadataResolver.Input("ME YOU(FEAT.백예린 OF 15&) - ", "ME YOU(FEAT.백예린 OF 15&)",
                        "San E (산이)")));
        assertEquals(new SongMetadataResolver.Resolved("Eyes dont lie", "CloudiLiii"), result.get(0));
        assertEquals(new SongMetadataResolver.Resolved("雨爱", "杨丞琳"), result.get(1));
        assertEquals(new SongMetadataResolver.Resolved("ME YOU(FEAT.백예린 OF 15&)", "San E (산이)"), result.get(2));
    }

    @Test
    void usesArtistsLearnedFromTagsAndRepeatedSidesPerSongInMixedFolders() {
        List<SongMetadataResolver.Resolved> result = SongMetadataResolver.resolve(List.of(
                plain("Knife Party - Bonfire"),
                new SongMetadataResolver.Input("Knife Party - Louder", "Louder", "Knife Party"),
                plain("Jay-Z - Song - Remix"),
                plain("Jay-Z - Other Song"),
                plain("周杰伦 - 晴天"),
                plain("周杰伦 - 七里香"),
                plain("Another - Brand New Day"),
                plain("Believer-Imagine_Dragons-20671173")));
        assertEquals(new SongMetadataResolver.Resolved("Bonfire", "Knife Party"), result.get(0));
        assertEquals(new SongMetadataResolver.Resolved("Louder", "Knife Party"), result.get(1));
        assertEquals(new SongMetadataResolver.Resolved("Song - Remix", "Jay-Z"), result.get(2));
        assertEquals(new SongMetadataResolver.Resolved("Other Song", "Jay-Z"), result.get(3));
        assertEquals(new SongMetadataResolver.Resolved("晴天", "周杰伦"), result.get(4));
        assertEquals(new SongMetadataResolver.Resolved("七里香", "周杰伦"), result.get(5));
        assertEquals(new SongMetadataResolver.Resolved("Another", "Brand New Day"), result.get(6));
        assertEquals(new SongMetadataResolver.Resolved("Believer", "Imagine Dragons"), result.get(7));
    }

    @Test
    void keepsNormalAccentedTagsAndInterestingSymbols() {
        List<SongMetadataResolver.Resolved> result = SongMetadataResolver.resolve(List.of(
                new SongMetadataResolver.Input("Björk - Jóga", "Jóga", "Björk"),
                new SongMetadataResolver.Input("酪梨 - 菓子", "酪梨", "菓子")));
        assertEquals(new SongMetadataResolver.Resolved("Jóga", "Björk"), result.get(0));
        assertEquals(new SongMetadataResolver.Resolved("酪梨", "菓子"), result.get(1));
    }
}
