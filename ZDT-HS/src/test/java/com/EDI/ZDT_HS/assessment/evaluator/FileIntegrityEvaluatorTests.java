package com.EDI.ZDT_HS.assessment.evaluator;

import com.EDI.ZDT_HS.domain.GovernedVersionEntity;
import com.EDI.ZDT_HS.repository.GovernedVersionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.when;

class FileIntegrityEvaluatorTests {

    private GovernedVersionRepository repo;
    private FileIntegrityEvaluator evaluator;

    @BeforeEach
    void setup() {
        repo = Mockito.mock(GovernedVersionRepository.class);
        evaluator = new FileIntegrityEvaluator(repo);
    }

    @Test
    void testRegisteredVersionWithMatchingSha256() throws Exception {
        Path tempFile = Files.createTempFile("model-test", ".onnx");
        Files.writeString(tempFile, "dummy model bytes");

        // Compute sha256 of dummy bytes:
        // java message digest of "dummy model bytes"
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest("dummy model bytes".getBytes());
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) sb.append(String.format("%02x", b & 0xff));
        String expectedHash = sb.toString();

        GovernedVersionEntity entity = new GovernedVersionEntity();
        entity.setVersionId("v-test");
        entity.setSourcePath(tempFile.toAbsolutePath().toString());
        entity.setSha256(expectedHash);

        when(repo.findById("v-test")).thenReturn(Optional.of(entity));

        Double result = evaluator.evaluate("v-test");
        assertEquals(1.0, result);

        Files.deleteIfExists(tempFile);
    }

    @Test
    void testRegisteredVersionWithMismatchedSha256() throws Exception {
        Path tempFile = Files.createTempFile("model-test-mismatch", ".onnx");
        Files.writeString(tempFile, "different content");

        GovernedVersionEntity entity = new GovernedVersionEntity();
        entity.setVersionId("v-test");
        entity.setSourcePath(tempFile.toAbsolutePath().toString());
        entity.setSha256("0000000000000000000000000000000000000000000000000000000000000000");

        when(repo.findById("v-test")).thenReturn(Optional.of(entity));

        Double result = evaluator.evaluate("v-test");
        assertEquals(0.0, result);

        Files.deleteIfExists(tempFile);
    }

    @Test
    void testUnregisteredVersionReturnsNull() {
        when(repo.findById("v-unknown")).thenReturn(Optional.empty());
        Double result = evaluator.evaluate("v-unknown");
        assertNull(result);
    }

    @Test
    void testRegisteredVersionWithMissingFileReturnsZero() {
        GovernedVersionEntity entity = new GovernedVersionEntity();
        entity.setVersionId("v-missing");
        entity.setSourcePath("non/existent/path/model.onnx");
        entity.setSha256("abc12345");

        when(repo.findById("v-missing")).thenReturn(Optional.of(entity));

        Double result = evaluator.evaluate("v-missing");
        assertEquals(0.0, result);
    }
}
