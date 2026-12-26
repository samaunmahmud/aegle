package com.aegle.fhir;

import com.aegle.security.Actor;
import com.aegle.security.ClinicianOnly;
import com.aegle.security.CurrentUserService;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The report in the form a hospital's record system can read: HL7 FHIR R4. */
@RestController
@RequestMapping("/api/studies/{studyId}/fhir")
@ClinicianOnly
public class FhirController {

    /** The media type for FHIR JSON; a FHIR server will not accept plain application/json. */
    public static final MediaType FHIR_JSON = MediaType.valueOf("application/fhir+json");

    private final FhirExportService export;
    private final CurrentUserService users;

    public FhirController(FhirExportService export, CurrentUserService users) {
        this.export = export;
        this.users = users;
    }

    @GetMapping(produces = "application/fhir+json")
    public ResponseEntity<Map<String, Object>> bundle(@PathVariable UUID studyId) {
        Actor actor = users.require();
        Map<String, Object> bundle = export.bundle(actor, studyId);
        return ResponseEntity.ok()
                .contentType(FHIR_JSON)
                // Patient data: never stored by a proxy or the browser's cache.
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header("Content-Disposition", "attachment; filename=\"aegle-report-" + studyId + ".json\"")
                .body(bundle);
    }
}
