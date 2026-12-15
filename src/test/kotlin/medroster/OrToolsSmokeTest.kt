package medroster

import com.google.ortools.Loader
import com.google.ortools.sat.CpModel
import com.google.ortools.sat.CpSolver
import com.google.ortools.sat.CpSolverStatus
import com.google.ortools.sat.LinearExpr
import kotlin.test.Test
import kotlin.test.assertEquals

/** Checks only that the native CP-SAT library loads and solves; no business rule here. */
class OrToolsSmokeTest {
    @Test
    fun `cp-sat solves a trivial model`() {
        Loader.loadNativeLibraries()
        val model = CpModel()
        val x = model.newIntVar(0, 10, "x")
        val y = model.newIntVar(0, 10, "y")
        model.addEquality(LinearExpr.sum(arrayOf(x, y)), 7)
        model.addGreaterThan(x, y)
        model.maximize(y)
        val solver = CpSolver()
        assertEquals(CpSolverStatus.OPTIMAL, solver.solve(model))
        assertEquals(4L, solver.value(x))
        assertEquals(3L, solver.value(y))
    }
}
