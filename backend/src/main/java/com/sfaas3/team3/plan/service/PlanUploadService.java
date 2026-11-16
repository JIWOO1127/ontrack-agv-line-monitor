package com.sfaas3.team3.plan.service;

import com.sfaas3.team3.masterdata.service.MasterDataQueryService;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** 활성 기준정보로 업로드를 검증하고 오류가 없는 계획만 저장한다. */
@Service
public class PlanUploadService {

    private final MasterDataQueryService masterData;
    private final PlanCsvValidator validator;
    private final PlanStorageAvailability storage;
    private final PlanStoreService store;

    public PlanUploadService(MasterDataQueryService masterData, PlanCsvValidator validator,
            PlanStorageAvailability storage, PlanStoreService store) {
        this.masterData = masterData;
        this.validator = validator;
        this.storage = storage;
        this.store = store;
    }

    public PlanSaveResult upload(byte[] file, long uploadedBy) {
        Set<String> specCodes = masterData.rows("specs").stream()
                .map(row -> row.get("spec_code"))
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .collect(Collectors.toSet());
        PlanCheck check = validator.validate(file, specCodes);
        if (!check.ok()) {
            throw new PlanInvalidException(check.errors());
        }
        storage.requirePlanTables();
        return store.save(file, check.plan(), uploadedBy);
    }
}
