package com.sfaas3.team3.localization.controller;

import com.sfaas3.team3.localization.service.UiTranslationService;
import com.sfaas3.team3.localization.service.UiTranslationService.Translation;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class UiTranslationController {
    private final UiTranslationService translations;

    public UiTranslationController(UiTranslationService translations) {
        this.translations = translations;
    }

    @GetMapping("/api/ui-translations/{language}")
    public Translation get(@PathVariable String language, @RequestParam(defaultValue = "0") int part) {
        return translations.get(language, part);
    }
}
