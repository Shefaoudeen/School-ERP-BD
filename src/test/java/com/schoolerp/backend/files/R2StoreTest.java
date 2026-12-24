package com.schoolerp.backend.files;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertTrue;

class R2StoreTest {
    /** The example that Amazon publishes for this signature. */
    @Test
    void signsLikeTheDocumentationSays() {
        String empty = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", time = "20130524T000000Z";
        var headers = new TreeMap<>(Map.of("host", "examplebucket.s3.amazonaws.com", "range", "bytes=0-9", "x-amz-content-sha256", empty, "x-amz-date", time));
        String made = R2Store.signature("GET", "/test.txt", headers, empty, time, "AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY", "us-east-1");
        assertTrue(made.endsWith("Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41"), made);
    }
}
