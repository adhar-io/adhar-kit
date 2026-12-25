package com.adhar.kit.batch.chunking;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChunkCodecTest {

    private static byte[] serialize(Object value) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(value);
        }
        return bytes.toByteArray();
    }

    @Test
    @DisplayName("JDK, Spring Batch and kit classes round-trip; a class from another package is refused as unreadable")
    void allow_list() throws Exception {
        ChunkCodec codec = new ChunkCodec(List.of());
        ArrayList<Long> items = new ArrayList<>(List.of(1L, 2L));
        assertThat(codec.decode(codec.encode(items), ArrayList.class)).isEqualTo(items);

        ChunkCodec narrow = new ChunkCodec(List.of());
        byte[] foreign = serialize(new java.util.ArrayList<>(List.of(new org.springframework.util.LinkedMultiValueMap<>())));
        assertThatThrownBy(() -> narrow.decode(foreign, ArrayList.class))
                .isInstanceOf(ChunkCodec.UnreadableChunkException.class);
        assertThat(new ChunkCodec(List.of("org.springframework.util.*")).decode(foreign, ArrayList.class)).hasSize(1);
    }

    @Test
    @DisplayName("an empty, garbled or wrongly typed body is unreadable, never a crash")
    void unreadable() {
        ChunkCodec codec = new ChunkCodec(List.of());
        assertThatThrownBy(() -> codec.decode(new byte[0], Object.class))
                .isInstanceOf(ChunkCodec.UnreadableChunkException.class);
        assertThatThrownBy(() -> codec.decode("not java".getBytes(), Object.class))
                .isInstanceOf(ChunkCodec.UnreadableChunkException.class);
        assertThatThrownBy(() -> codec.decode(codec.encode(5L), String.class))
                .isInstanceOf(ChunkCodec.UnreadableChunkException.class);
    }
}
