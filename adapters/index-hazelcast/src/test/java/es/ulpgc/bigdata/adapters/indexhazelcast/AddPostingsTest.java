package es.ulpgc.bigdata.adapters.indexhazelcast;

import org.junit.jupiter.api.Test;

import java.util.AbstractMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class AddPostingsTest {

    @Test
    void theUnionIsSortedAndWithoutRepetitions() {
        assertArrayEquals(new int[]{1, 2, 3, 5, 8, 9}, AddPostings.union(new int[]{2, 5, 8}, new int[]{1, 2, 3, 9}));
        assertArrayEquals(new int[]{4}, AddPostings.union(new int[]{}, new int[]{4}));
    }

    @Test
    void addingIdsThatAreAlreadyThereKeepsTheSameList() {
        int[] list = {1, 4, 7};

        assertSame(list, AddPostings.union(list, new int[]{4, 7}));
        assertSame(list, AddPostings.union(list, new int[]{}));
    }

    @Test
    void anEntryIsCreatedOrMergedAndOnlyRewrittenWhenItChanges() {
        AddPostings add = new AddPostings(Map.of("whale", new int[]{3, 9}));

        Map.Entry<String, int[]> fresh = new AbstractMap.SimpleEntry<>("whale", null);
        add.process(fresh);
        assertArrayEquals(new int[]{3, 9}, fresh.getValue());

        int[] existing = {1, 3, 9};
        Map.Entry<String, int[]> same = new AbstractMap.SimpleEntry<>("whale", existing);
        add.process(same);
        assertSame(existing, same.getValue());

        Map.Entry<String, int[]> other = new AbstractMap.SimpleEntry<>("sea", new int[]{2});
        add.process(other);
        assertArrayEquals(new int[]{2}, other.getValue());
    }
}
