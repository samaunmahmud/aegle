package com.aegle.dicomsr;

import com.aegle.security.Actor;
import com.aegle.security.ClinicianOnly;
import com.aegle.security.CurrentUserService;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Hands a study's AI findings to the imaging archive, in the archive's own language. */
@RestController
@RequestMapping("/api/studies")
@ClinicianOnly
public class SrController {

    private static final MediaType DICOM = MediaType.parseMediaType("application/dicom");

    private final SrExportService exports;
    private final CurrentUserService users;

    public SrController(SrExportService exports, CurrentUserService users) {
        this.exports = exports;
        this.users = users;
    }

    /**
     * The study's findings as a Comprehensive 3D SR.
     *
     * <p>The two headers are there so a caller can tell, without parsing the DICOM, whether what
     * it just fetched carries a clinician's signature — a queue that forwards reports to an
     * archive should be able to hold the unsigned ones back without reading a content tree.
     */
    @GetMapping(value = "/{studyId}/dicom-sr", produces = "application/dicom")
    public ResponseEntity<byte[]> dicomSr(@PathVariable UUID studyId) {
        Actor actor = users.require();
        SrExportService.SrExport export = exports.export(actor, studyId);
        return ResponseEntity.ok()
                .contentType(DICOM)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(export.filename()).build().toString())
                .header("X-Aegle-SR-Verified", Boolean.toString(export.verified()))
                .header("X-Aegle-SR-Findings", export.findings() + "/" + export.reviewed())
                .body(export.bytes());
    }
}
