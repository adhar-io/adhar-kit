package com.adhar.kit.batch.chunking;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InvalidClassException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * How a chunk request and its reply travel (design 0025 §5.11): Java serialization, the form
 * Spring Batch Integration's {@code ChunkRequest} and {@code ChunkResponse} are built for, read back
 * through an allow-list. A message whose graph names a class outside {@code java.*}, Spring
 * Batch's packages and the trusted packages is refused before it is instantiated, which makes it a
 * poison chunk (dead-lettered) rather than code run on a worker.
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public final class ChunkCodec {

    /** The content type of an encoded chunk or reply. */
    public static final String CONTENT_TYPE = "application/x-java-serialized-object";

    /** Packages always trusted: the JDK's, the chunk protocol's and the kit's own classes. */
    static final List<String> ALWAYS_TRUSTED = List.of("java", "org.springframework.batch", "com.adhar.kit.batch");

    private final List<String> trusted;

    /**
     * @param trustedPackages packages (each covers its sub-packages) whose classes a message may
     *                        name besides {@link #ALWAYS_TRUSTED}
     */
    public ChunkCodec(Collection<String> trustedPackages) {
        List<String> all = new ArrayList<>(ALWAYS_TRUSTED);
        trustedPackages.stream().map(String::strip).filter(name -> !name.isEmpty())
                .map(name -> name.endsWith(".*") ? name.substring(0, name.length() - 2) : name).forEach(all::add);
        this.trusted = List.copyOf(all);
    }

    /**
     * @return the trusted packages, the always-trusted ones first
     */
    public List<String> trustedPackages() {
        return trusted;
    }

    /**
     * @param value a request or a reply
     * @return its bytes
     */
    public byte[] encode(Serializable value) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(value);
        } catch (IOException ex) {
            throw new IllegalStateException("Could not serialize " + value.getClass().getName() + ": every item of a "
                    + "chunked step must be java.io.Serializable", ex);
        }
        return bytes.toByteArray();
    }

    /**
     * @param bytes a message body
     * @param type  what it must be
     * @param <T>   the type
     * @return the object
     * @throws UnreadableChunkException when the body is not one, or names an untrusted class
     */
    public <T> T decode(byte[] bytes, Class<T> type) {
        if (bytes == null || bytes.length == 0) {
            throw new UnreadableChunkException("the message is empty");
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            in.setObjectInputFilter(this::check);
            Object value = in.readObject();
            if (!type.isInstance(value)) {
                throw new UnreadableChunkException("the message is a " + (value == null ? "null" : value.getClass().getName())
                        + ", not a " + type.getName());
            }
            return type.cast(value);
        } catch (InvalidClassException ex) {
            throw new UnreadableChunkException("it names a class this worker does not trust (" + ex.getMessage()
                    + "); add its package to adhar.batch.chunking.trusted-packages", ex);
        } catch (IOException | ClassNotFoundException | RuntimeException ex) {
            if (ex instanceof UnreadableChunkException unreadable) {
                throw unreadable;
            }
            throw new UnreadableChunkException("it is not a serialized " + type.getSimpleName() + ": "
                    + ex.getClass().getName() + ": " + ex.getMessage(), ex);
        }
    }

    private ObjectInputFilter.Status check(ObjectInputFilter.FilterInfo info) {
        Class<?> type = info.serialClass();
        if (type == null) {
            return ObjectInputFilter.Status.UNDECIDED;
        }
        while (type.isArray()) {
            type = type.getComponentType();
        }
        if (type.isPrimitive()) {
            return ObjectInputFilter.Status.ALLOWED;
        }
        String name = type.getName();
        for (String trustedPackage : trusted) {
            if (name.startsWith(trustedPackage + ".")) {
                return ObjectInputFilter.Status.ALLOWED;
            }
        }
        return ObjectInputFilter.Status.REJECTED;
    }

    /** A message that is not a chunk request or reply this pod may read: a poison message. */
    public static final class UnreadableChunkException extends RuntimeException {

        UnreadableChunkException(String message) {
            super(message);
        }

        UnreadableChunkException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
