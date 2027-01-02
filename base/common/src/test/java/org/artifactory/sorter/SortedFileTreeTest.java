package org.artifactory.sorter;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.api.context.ArtifactoryContext;
import org.artifactory.api.context.ArtifactoryContextThreadBinder;
import org.artifactory.aql.result.Row;
import org.artifactory.test.ArtifactoryHomeBoundJUnitTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.io.File;
import java.io.IOException;
import java.util.Comparator;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

/**
 * @author Shahar Palmor
 */
class SortedFileTreeTest extends ArtifactoryHomeBoundJUnitTest {
    @Mock
    private ArtifactoryContext context;
    @Mock
    private ObjectMapper objectMapper;
    private AutoCloseable mocks;

    @BeforeEach
    public void setUp() {
        mocks = MockitoAnnotations.openMocks(this);
        ArtifactoryContextThreadBinder.bind(context);
        when(context.getArtifactoryHome()).thenReturn(getOrCreateArtifactoryHomeStub());

    }

    @AfterEach
    public void finish() throws Exception {
        mocks.close();
        ArtifactoryContextThreadBinder.unbind();
    }

    private static TreeSet<Row> emptyRows() {
        return new TreeSet<>(Comparator.comparing(Row::getItemDepth).thenComparing(Row::getItemPath)
                .thenComparing(Row::getItemName));
    }

    @Test
    public void testAddSortedFileTree() throws IOException {
        SortedFileTree sortedFileTree = spy(new SortedFileTree());
        sortedFileTree.addSortedFileTree(objectMapper, emptyRows());
        Assertions.assertEquals(1, sortedFileTree.getFiles().size());
    }

    @Test
    public void testAddSortedFileTreeFails() throws IOException {
        SortedFileTree sortedFileTree = spy(new SortedFileTree());
        doThrow(IOException.class).when(objectMapper).writeValue((File) any(), any());
        TreeSet<Row> rows = emptyRows();
        assertThrows(IOException.class, () -> sortedFileTree.addSortedFileTree(objectMapper, rows));
        assertTrue(sortedFileTree.getFiles().isEmpty());
    }
}