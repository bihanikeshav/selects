package app.selects.mobile.util

/** Items 0 until [size], joined into sets; [root] names the set an item is in. */
class UnionFind(size: Int) {
    private val parent = IntArray(size) { it }

    fun root(i: Int): Int {
        var r = i
        while (parent[r] != r) r = parent[r]
        return r
    }

    /** [a]'s set joins [b]'s. */
    fun join(a: Int, b: Int) {
        parent[root(a)] = root(b)
    }
}
