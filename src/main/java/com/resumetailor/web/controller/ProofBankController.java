package com.resumetailor.web.controller;

import com.resumetailor.domain.model.Fact;
import com.resumetailor.domain.model.Profile;
import com.resumetailor.domain.model.Role;
import com.resumetailor.domain.model.Skill;
import com.resumetailor.service.ImportService;
import com.resumetailor.service.ProofBankService;
import com.resumetailor.web.auth.Principal;
import com.resumetailor.web.dto.ApiResponse;
import com.resumetailor.web.dto.RunView;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Profile, import, roles, facts and skills. */
@RestController
@RequestMapping("/api")
public class ProofBankController {

    public record ImportRequest(String text, String s3Key) {
    }

    public record ConfirmRequest(List<String> factIds) {
    }

    public record SkillPatch(Boolean notUsed, List<String> aliases, String name) {
    }

    public record RoleWithFacts(Role role, List<Fact> facts) {
    }

    private final ProofBankService bank;
    private final ImportService imports;

    public ProofBankController(ProofBankService bank, ImportService imports) {
        this.bank = bank;
        this.imports = imports;
    }

    @GetMapping("/profile")
    public ApiResponse<Profile> profile() {
        return ApiResponse.ok(bank.profile(Principal.currentUserId()));
    }

    @PutMapping("/profile")
    public ApiResponse<Profile> saveProfile(@RequestBody Profile profile) {
        return ApiResponse.ok(bank.saveProfile(Principal.currentUserId(), profile));
    }

    @PostMapping("/profile/import/header")
    public ApiResponse<ImportService.HeaderResult> header(@RequestBody ImportRequest in) {
        return ApiResponse.ok(imports.header(Principal.currentUserId(), in.text(), in.s3Key()));
    }

    @PostMapping("/profile/import")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<RunView> importResume(@RequestBody ImportRequest in) {
        return ApiResponse.ok(RunView.of(imports.start(Principal.currentUserId(), in.text(), in.s3Key())));
    }

    /** The whole proof bank in one call: roles newest first, each with its facts. */
    @GetMapping("/roles")
    public ApiResponse<List<RoleWithFacts>> roles() {
        ProofBankService.Snapshot s = bank.snapshot(Principal.currentUserId());
        Map<String, List<Fact>> byRole = new LinkedHashMap<>();
        s.facts().stream().sorted(java.util.Comparator.comparing(Fact::createdAt))
                .forEach(f -> byRole.computeIfAbsent(f.roleId(), k -> new ArrayList<>()).add(f));
        return ApiResponse.ok(s.roles().stream()
                .map(r -> new RoleWithFacts(r, byRole.getOrDefault(r.roleId(), List.of()))).toList());
    }

    @PostMapping("/roles")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Role> createRole(@RequestBody ProofBankService.RoleInput in) {
        return ApiResponse.ok(bank.createRole(Principal.currentUserId(), in));
    }

    @PatchMapping("/roles/{roleId}")
    public ApiResponse<Role> updateRole(@PathVariable String roleId, @RequestBody ProofBankService.RoleInput in) {
        return ApiResponse.ok(bank.updateRole(Principal.currentUserId(), roleId, in));
    }

    @DeleteMapping("/roles/{roleId}")
    public ApiResponse<Void> deleteRole(@PathVariable String roleId) {
        bank.deleteRole(Principal.currentUserId(), roleId);
        return ApiResponse.ok(null);
    }

    @PostMapping("/facts")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Fact> createFact(@RequestBody ProofBankService.FactInput in) {
        return ApiResponse.ok(bank.createFact(Principal.currentUserId(), in, "manual"));
    }

    @PatchMapping("/facts/{factId}")
    public ApiResponse<Fact> updateFact(@PathVariable String factId, @RequestBody ProofBankService.FactInput in) {
        return ApiResponse.ok(bank.updateFact(Principal.currentUserId(), factId, in));
    }

    @PostMapping("/facts/confirm")
    public ApiResponse<Map<String, Integer>> confirm(@RequestBody ConfirmRequest in) {
        int n = bank.confirmFacts(Principal.currentUserId(), in.factIds() == null ? List.of() : in.factIds());
        return ApiResponse.ok(Map.of("confirmed", n));
    }

    @DeleteMapping("/facts/{factId}")
    public ApiResponse<Void> deleteFact(@PathVariable String factId) {
        bank.deleteFact(Principal.currentUserId(), factId);
        return ApiResponse.ok(null);
    }

    @GetMapping("/skills")
    public ApiResponse<List<ProofBankService.SkillView>> skills() {
        return ApiResponse.ok(bank.skills(Principal.currentUserId()));
    }

    @PatchMapping("/skills/{slug}")
    public ApiResponse<Skill> updateSkill(@PathVariable String slug, @RequestBody SkillPatch in) {
        return ApiResponse.ok(bank.updateSkill(Principal.currentUserId(), slug, in.notUsed(), in.aliases(), in.name()));
    }
}
