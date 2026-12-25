package com.adhar.kit.batch.chunking;

import org.springframework.batch.core.step.StepContribution;
import org.springframework.batch.core.step.item.ChunkProcessor;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The part of a chunk step a remote worker (or a local-chunking thread) runs (design 0025 §5.11):
 * the step's processor over the chunk's items and its writer over what the processor keeps, in ONE
 * transaction of the step's transaction manager. {@link #process} returns only once that
 * transaction has committed, which is what lets a worker acknowledge the chunk after the commit
 * and never before: a worker killed before it returns leaves the message unacknowledged, and the
 * broker hands it to another worker.
 *
 * <p>A processor returning {@code null} filters the item (counted as filtered). Any exception rolls
 * the transaction back and propagates: there is no item-level skip or retry on a worker, the chunk
 * as a whole is retried once and then dead-lettered ({@link ChunkWorker}).</p>
 *
 * @param <I> the type read
 * @param <O> the type written
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public class TransactionalChunkProcessor<I, O> implements ChunkProcessor<I> {

    private final ItemProcessor<? super I, ? extends O> processor;
    private final ItemWriter<? super O> writer;
    private final TransactionTemplate transaction;

    /**
     * @param processor          the step's processor, {@code null} to write the items as read
     * @param writer             the step's writer
     * @param transactionManager the step's transaction manager
     */
    public TransactionalChunkProcessor(ItemProcessor<? super I, ? extends O> processor, ItemWriter<? super O> writer,
                                       PlatformTransactionManager transactionManager) {
        this.processor = processor;
        this.writer = writer;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public void process(Chunk<I> chunk, StepContribution contribution) throws Exception {
        try {
            transaction.executeWithoutResult(status -> {
                try {
                    write(chunk, contribution);
                } catch (RuntimeException ex) {
                    throw ex;
                } catch (Exception ex) {
                    throw new ChunkFailure(ex);
                }
            });
        } catch (ChunkFailure failure) {
            throw (Exception) failure.getCause();
        }
    }

    @SuppressWarnings("unchecked")
    private void write(Chunk<I> chunk, StepContribution contribution) throws Exception {
        Chunk<O> outputs = new Chunk<>();
        long filtered = 0;
        for (I item : chunk) {
            O output = processor == null ? (O) item : processor.process(item);
            if (output == null) {
                filtered++;
            } else {
                outputs.add(output);
            }
        }
        if (!outputs.isEmpty()) {
            writer.write(outputs);
        }
        // Counted only once the transaction is about to commit: a rollback leaves the contribution as it was.
        contribution.incrementFilterCount(filtered);
        contribution.incrementWriteCount(outputs.size());
    }

    /** Carries a checked exception out of the transaction callback. */
    private static final class ChunkFailure extends RuntimeException {

        ChunkFailure(Exception cause) {
            super(cause);
        }
    }
}
