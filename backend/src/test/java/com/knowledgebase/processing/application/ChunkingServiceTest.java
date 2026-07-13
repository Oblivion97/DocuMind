package com.knowledgebase.processing.application;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ChunkingServiceTest {

    private final ChunkingService chunkingService = new ChunkingService();

    @Test
    void blankInputProducesNoChunks() {
        assertThat(chunkingService.chunk(null)).isEmpty();
        assertThat(chunkingService.chunk("")).isEmpty();
        assertThat(chunkingService.chunk("   \n  \n")).isEmpty();
    }

    @Test
    void shortTextBelowMinimumStillProducesOneChunk() {
        List<ChunkingService.TextChunk> chunks = chunkingService.chunk("A short single line of text.");

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).text()).isEqualTo("A short single line of text.");
        assertThat(chunks.get(0).order()).isZero();
    }

    @Test
    void longTextSplitsIntoMultipleOrderedChunks() {
        String longLine = "x".repeat(400);
        String pageText = String.join("\n", longLine, longLine, longLine, longLine);

        List<ChunkingService.TextChunk> chunks = chunkingService.chunk(pageText);

        assertThat(chunks).hasSizeGreaterThan(1);
        for (int i = 0; i < chunks.size(); i++) {
            assertThat(chunks.get(i).order()).isEqualTo(i);
        }
        // every chunk's line range should be non-negative and monotonically sane
        for (ChunkingService.TextChunk chunk : chunks) {
            assertThat(chunk.startLine()).isGreaterThanOrEqualTo(0);
            assertThat(chunk.endLine()).isGreaterThanOrEqualTo(chunk.startLine());
        }
    }

    @Test
    void shortTrailingRemainderFoldsIntoPreviousChunkRatherThanBeingDropped() {
        String longLine = "y".repeat(1000);
        String pageText = longLine + "\ntail";

        List<ChunkingService.TextChunk> chunks = chunkingService.chunk(pageText);

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).text()).contains("tail");
    }
}
