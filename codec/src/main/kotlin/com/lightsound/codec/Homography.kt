package com.lightsound.codec

/** 3x3 projective mapping between two quadrilaterals. */
internal class Homography private constructor(private val h: DoubleArray) {
    fun map(point: PointD): PointD {
        val denominator = h[6] * point.x + h[7] * point.y + 1.0
        require(kotlin.math.abs(denominator) > 1e-12) { "point maps to infinity" }
        return PointD(
            (h[0] * point.x + h[1] * point.y + h[2]) / denominator,
            (h[3] * point.x + h[4] * point.y + h[5]) / denominator,
        )
    }

    companion object {
        fun fromFourPoints(source: List<PointD>, destination: List<PointD>): Homography {
            require(source.size == 4 && destination.size == 4)
            val matrix = Array(8) { DoubleArray(9) }
            for (index in 0 until 4) {
                val x = source[index].x
                val y = source[index].y
                val u = destination[index].x
                val v = destination[index].y
                val row = index * 2
                matrix[row][0] = x
                matrix[row][1] = y
                matrix[row][2] = 1.0
                matrix[row][6] = -x * u
                matrix[row][7] = -y * u
                matrix[row][8] = u

                matrix[row + 1][3] = x
                matrix[row + 1][4] = y
                matrix[row + 1][5] = 1.0
                matrix[row + 1][6] = -x * v
                matrix[row + 1][7] = -y * v
                matrix[row + 1][8] = v
            }
            val solved = solve(matrix)
            return Homography(doubleArrayOf(solved[0], solved[1], solved[2], solved[3], solved[4], solved[5], solved[6], solved[7], 1.0))
        }

        private fun solve(matrix: Array<DoubleArray>): DoubleArray {
            val size = matrix.size
            for (column in 0 until size) {
                var pivot = column
                for (row in column + 1 until size) {
                    if (kotlin.math.abs(matrix[row][column]) > kotlin.math.abs(matrix[pivot][column])) pivot = row
                }
                require(kotlin.math.abs(matrix[pivot][column]) > 1e-12) { "finder points do not define a homography" }
                val temporary = matrix[column]
                matrix[column] = matrix[pivot]
                matrix[pivot] = temporary

                val divisor = matrix[column][column]
                for (entry in column until size + 1) matrix[column][entry] /= divisor
                for (row in 0 until size) {
                    if (row == column) continue
                    val multiplier = matrix[row][column]
                    for (entry in column until size + 1) matrix[row][entry] -= multiplier * matrix[column][entry]
                }
            }
            return DoubleArray(size) { matrix[it][size] }
        }
    }
}
