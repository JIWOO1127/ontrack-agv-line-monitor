package com.sfaas3.team3.fms.masterdata.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.masterdata.domain.MasterData;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.KitPolicy;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** T3-45: 재고 기준(`inventory_policy.json`)을 읽는다. */
class KitPolicyLoaderTest {
    static final Path DIR = Path.of("..", "docs", "design", "master-data");

    @Test
    void readsInventoryPolicyRows() {
        MasterData md = MasterDataLoader.load(DIR);
        assertEquals(6, md.kitPolicies().size(), "S1·S2·S3 한 개씩, S4 세 개");
        KitPolicy s2 = md.kitPolicy("S2", "KIT-S2").orElseThrow();
        assertEquals(6, s2.initStock());
        assertEquals(8, s2.maxStock());
        assertEquals(3, s2.reorderPoint());
        assertEquals(5, s2.supplyQty());
    }

    @Test
    void unknownZoneKitCombinationIsEmpty() {
        MasterData md = MasterDataLoader.load(DIR);
        assertTrue(md.kitPolicy("S1", "KIT-S2").isEmpty());
        assertTrue(md.kitPolicy("S9", "KIT-S1").isEmpty());
    }

    @Test
    void sameKitInDifferentZonesIsCountedSeparately() {
        MasterData md = MasterDataLoader.load(DIR);
        assertTrue(md.kitPolicy("S4", "KIT-S1").isPresent());
        assertTrue(md.kitPolicy("S1", "KIT-S1").isPresent());
    }

    @Test
    void existingFiveArgConstructorStillWorksWithoutPolicies() {
        MasterData md = new MasterData(null, java.util.Map.of(), java.util.Map.of(), java.util.Map.of(),
                MasterData.Settings.defaults());
        assertTrue(md.kitPolicies().isEmpty());
    }
}
