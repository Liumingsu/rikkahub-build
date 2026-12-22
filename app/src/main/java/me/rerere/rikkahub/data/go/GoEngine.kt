package me.rerere.rikkahub.data.go

/**
 * 围棋规则内核。
 *
 * 只管三件事：气、提子、打劫。不管禁入点的花哨判定，用最直白的写法。
 */
object GoEngine {

    fun index(size: Int, x: Int, y: Int): Int = y * size + x

    fun neighbors(size: Int, x: Int, y: Int): List<Pair<Int, Int>> {
        val out = mutableListOf<Pair<Int, Int>>()
        if (x > 0) out.add(x - 1 to y)
        if (x < size - 1) out.add(x + 1 to y)
        if (y > 0) out.add(x to y - 1)
        if (y < size - 1) out.add(x to y + 1)
        return out
    }

    /** 找一块连着的同色棋，返回它的所有点和所有气。 */
    fun group(board: IntArray, size: Int, x: Int, y: Int): Pair<Set<Int>, Set<Int>> {
        val stone = board[index(size, x, y)]
        if (stone == EMPTY) return emptySet<Int>() to emptySet()
        val stones = mutableSetOf<Int>()
        val liberties = mutableSetOf<Int>()
        val stack = ArrayDeque<Int>()
        stack.addLast(index(size, x, y))
        stones.add(index(size, x, y))
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            val cx = cur % size
            val cy = cur / size
            for ((nx, ny) in neighbors(size, cx, cy)) {
                val ni = index(size, nx, ny)
                when (board[ni]) {
                    EMPTY -> liberties.add(ni)
                    stone -> if (stones.add(ni)) stack.addLast(ni)
                }
            }
        }
        return stones to liberties
    }

    fun libertyCount(board: IntArray, size: Int, x: Int, y: Int): Int =
        group(board, size, x, y).second.size

    sealed class MoveResult {
        data class Ok(val board: IntArray, val captured: List<Int>) : MoveResult()
        data object Occupied : MoveResult()
        data object Suicide : MoveResult()
        data object Ko : MoveResult()
        data object OutOfBoard : MoveResult()
    }

    /**
     * 落子。[koPoint] 是上一手提掉的那个单子点，不能再马上提回来。
     */
    fun play(
        board: IntArray,
        size: Int,
        x: Int,
        y: Int,
        stone: Int,
        koPoint: Int = -1,
    ): MoveResult {
        if (x !in 0 until size || y !in 0 until size) return MoveResult.OutOfBoard
        val idx = index(size, x, y)
        if (board[idx] != EMPTY) return MoveResult.Occupied
        if (idx == koPoint) return MoveResult.Ko

        val next = board.copyOf()
        next[idx] = stone
        val opponent = if (stone == BLACK) WHITE else BLACK

        val captured = mutableListOf<Int>()
        for ((nx, ny) in neighbors(size, x, y)) {
            val ni = index(size, nx, ny)
            if (next[ni] == opponent) {
                val (stones, libs) = group(next, size, nx, ny)
                if (libs.isEmpty()) {
                    stones.forEach { next[it] = EMPTY }
                    captured.addAll(stones)
                }
            }
        }

        if (captured.isEmpty()) {
            val (_, ownLibs) = group(next, size, x, y)
            if (ownLibs.isEmpty()) return MoveResult.Suicide
        }

        return MoveResult.Ok(next, captured)
    }

    /** 这一手之后的打劫点：只提了一个子、且新子自己也只剩一口气。 */
    fun koPointAfter(board: IntArray, size: Int, x: Int, y: Int, captured: List<Int>): Int {
        if (captured.size != 1) return -1
        if (libertyCount(board, size, x, y) != 1) return -1
        return captured.first()
    }

    /** 粗算地盘：数子法，只数被一方完全围住的空点。 */
    fun score(board: IntArray, size: Int): Pair<Int, Int> {
        var black = 0
        var white = 0
        val visited = BooleanArray(board.size)
        for (i in board.indices) {
            when (board[i]) {
                BLACK -> black++
                WHITE -> white++
                else -> {
                    if (visited[i]) continue
                    val region = mutableSetOf<Int>()
                    val borders = mutableSetOf<Int>()
                    val stack = ArrayDeque<Int>()
                    stack.addLast(i)
                    visited[i] = true
                    while (stack.isNotEmpty()) {
                        val cur = stack.removeLast()
                        region.add(cur)
                        val cx = cur % size
                        val cy = cur / size
                        for ((nx, ny) in neighbors(size, cx, cy)) {
                            val ni = index(size, nx, ny)
                            when (board[ni]) {
                                EMPTY -> if (!visited[ni]) {
                                    visited[ni] = true
                                    stack.addLast(ni)
                                }
                                else -> borders.add(board[ni])
                            }
                        }
                    }
                    when {
                        borders.size == 1 && borders.contains(BLACK) -> black += region.size
                        borders.size == 1 && borders.contains(WHITE) -> white += region.size
                    }
                }
            }
        }
        return black to white
    }

    const val EMPTY = 0
    const val BLACK = 1
    const val WHITE = 2
}
