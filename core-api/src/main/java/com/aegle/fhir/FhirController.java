package com.aegle.fhir;

import com.aegle.security.Actor;
import com.aegle.security.ClinicianOnly;
import com.aegle.security.CurrentUserService;
import com.aegle.fhir.signing.ReportSigner;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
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
    private final ReportSigner signer;

    public FhirController(FhirExportService export, CurrentUserService users, ReportSigner signer) {
        this.export = export;
        this.users = users;
        this.signer = signer;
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

    /**
     * Checks a report that has come back, against the hospital's public key.
     *
     * <p>Here so that a signature can be checked without Aegle's database: the answer depends only
     * on the bytes posted and the configured key. A receiving system should prefer to check it
     * itself -- the whole point of a detached JWS is that it needs nothing of the issuer -- but a
     * hospital that has not built that yet still needs a way to ask.
     */
    @PostMapping(path = "/verify", consumes = {"application/fhir+json", MediaType.APPLICATION_JSON_VALUE})
    public ResponseEntity<ReportSigner.Checked> verify(@PathVariable UUID studyId,
                                                       @RequestBody Map<String, Object> bundle) {
        users.require();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .body(signer.check(bundle));
    }
}
