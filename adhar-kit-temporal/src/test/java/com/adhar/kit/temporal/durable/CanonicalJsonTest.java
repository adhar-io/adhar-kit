package com.adhar.kit.temporal.durable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The kit's spec hash is the interpreter's, byte for byte: a DurableRun created with any other hash is
 * refused DefinitionChanged before it runs.
 */
class CanonicalJsonTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void theInterpretersSharedVectorsHashAlike() throws Exception {
        JsonNode vectors;
        try (InputStream in = getClass().getResourceAsStream("/durable/spec-hash-v1.json")) {
            vectors = JSON.readTree(in).path("specHash");
        }
        assertThat(vectors.size()).isPositive();
        for (JsonNode v : vectors) {
            assertThat(CanonicalJson.write(v.path("spec"))).isEqualTo(v.path("canonical").asText());
            assertThat(CanonicalJson.specHash(v.path("spec"))).isEqualTo(v.path("hash").asText());
        }
    }

    /**
     * Computed with Go's encoding/json the way spec.go does (keys sorted as UTF-8 bytes, HTML not escaped,
     * the dynamic client's int64/float64), over the scalars the shared vectors do not reach.
     */
    @Test
    void numbersEscapesAndKeyOrderMatchGo() throws Exception {
        JsonNode spec = JSON.readTree("""
                {"contract":1,"entrypoint":"main",
                 "numbers":[-7,0.5,3.0,1e21,1.5e-7,123456789.125,1e-6,-2.5e22,9007199254740993],
                 "text":"tab\\there \\"q\\" back\\\\slash \\b\\f\\n\\r \\u0001 \\u007f \\u2028\\u2029 <&> \\u00e9 \\ud83d\\ude00",
                 "zz":true,"aa":null,"Zed":false,"\\u00e9":"x","\\ud83d\\ude00":"y","\\uff5e":"z"}
                """);

        assertThat(CanonicalJson.write(spec)).isEqualTo("{\"Zed\":false,\"aa\":null,\"contract\":1,\"entrypoint\":\"main\","
                + "\"numbers\":[-7,0.5,3,1e+21,1.5e-7,123456789.125,0.000001,-2.5e+22,9007199254740993],"
                + "\"text\":\"tab\\there \\\"q\\\" back\\\\slash \\b\\f\\n\\r \\u0001 \u007f \\u2028\\u2029 <&> é 😀\","
                + "\"zz\":true,\"é\":\"x\",\"～\":\"z\",\"😀\":\"y\"}");
        assertThat(CanonicalJson.specHash(spec)).isEqualTo("sha256:eb90761609f7cf86268e48c3fd3b2ca85b684a9505e44424eb96ce820225ff5b");
    }

    @Test
    void floatsTakeGosForm() {
        assertThat(CanonicalJson.goFloat(0.0)).isEqualTo("0");
        assertThat(CanonicalJson.goFloat(-0.0)).isEqualTo("-0");
        assertThat(CanonicalJson.goFloat(1e-7)).isEqualTo("1e-7");
        assertThat(CanonicalJson.goFloat(1.25e100)).isEqualTo("1.25e+100");
        assertThat(CanonicalJson.goFloat(-1e-10)).isEqualTo("-1e-10");
        assertThat(CanonicalJson.goFloat(999999999999999900000.0)).isEqualTo("999999999999999900000");
        assertThatThrownBy(() -> CanonicalJson.goFloat(Double.NaN)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aLoneSurrogateBecomesTheReplacementCharacter() {
        StringBuilder out = new StringBuilder();
        CanonicalJson.string("a\ud800b", out);

        assertThat(out).hasToString("\"a�b\"");
    }

    @Test
    void keysSortByCodePointNotByUtf16() {
        assertThat(CanonicalJson.compareCodePoints("～", "😀")).isNegative();
        assertThat("～".compareTo("😀")).as("Java's own order differs here").isPositive();
        assertThat(CanonicalJson.compareCodePoints("ab", "a")).isPositive();
        assertThat(CanonicalJson.compareCodePoints("a", "a")).isZero();
    }

    @Test
    void anAbsentSpecIsNull() {
        assertThat(CanonicalJson.write(null)).isEqualTo("null");
        assertThat(CanonicalJson.write(JSON.missingNode())).isEqualTo("null");
    }
}
