package space.kscience.krootio.tests

import space.kscience.krootio.event.BranchView
import space.kscience.krootio.event.readBranchesData
import space.kscience.krootio.utils.KRootFile
import space.kscience.krootio.utils.branchesByName
import space.kscience.dataforge.meta.*
import space.kscience.dataforge.meta.get
import java.io.File
import java.lang.ref.WeakReference
import kotlin.test.*

class FileReadingTests {

    private data class Target(val file: File, val treeKey: String, val branches: List<String>, val scanEntries: Long) {
        val label get() = "${file.name} [$treeKey]"
    }

    private companion object {
        const val RESOURCE_DIR = "roots"
        const val DEFAULT_SCAN_ENTRIES = 500L

        fun param(property: String, env: String): String? =
            System.getProperty(property)?.takeIf { it.isNotBlank() }
                ?: System.getenv(env)?.takeIf { it.isNotBlank() }
    }

    private val resourceFiles: List<File> by lazy {
        val url = FileReadingTests::class.java.getResource("/$RESOURCE_DIR")
            ?: fail("нет папки src/test/resources/$RESOURCE_DIR")
        val dir = File(url.toURI())
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".root") }.orEmpty().sortedBy { it.name }
        assertTrue(files.isNotEmpty(), "в ${dir.path} нет .root-файлов")
        files
    }

    private val externalFile: File? by lazy {
        param("root.test.file", "ROOT_TEST_FILE")?.let { path ->
            File(path).also { require(it.isFile) { "root.test.file: файл не найден: $path" } }
        }
    }

    private val targets: List<Target> by lazy {
        val external = externalFile
        val requestedTree = param("root.test.tree", "ROOT_TEST_TREE")
        val requestedBranches = param("root.test.branches", "ROOT_TEST_BRANCHES")
            ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val scan = param("root.test.scanEntries", "ROOT_TEST_SCAN_ENTRIES")
            ?.let { requireNotNull(it.toLongOrNull()?.takeIf { n -> n > 0 }) { "root.test.scanEntries: ожидается положительное число, получено '$it'" } }
            ?: DEFAULT_SCAN_ENTRIES

        val result = mutableListOf<Target>()
        for (file in resourceFiles) {
            for (key in treeKeys(file)) result += Target(file, key, emptyList(), scan)
        }
        if (external != null) {
            val keys = treeKeys(external).filter { requestedTree == null || it == requestedTree || it.substringBeforeLast(';') == requestedTree }
            require(keys.isNotEmpty()) { "в ${external.path} нет дерева '$requestedTree', есть: ${treeKeys(external)}" }
            for (key in keys) result += Target(external, key, requestedBranches, scan)
        }
        assertTrue(result.isNotEmpty(), "ни в одном файле нет деревьев")
        result
    }

    private fun treeKeys(file: File): List<String> =
        KRootFile.open(file.path).use { f ->
            f.trees().keys
                .groupBy { it.substringBeforeLast(';') }
                .values
                .map { cycles -> cycles.maxBy { it.substringAfterLast(';', "0").toIntOrNull() ?: 0 } }
        }

    private class Opened(val target: Target, val file: KRootFile, val tree: BranchView) {
        val branches: List<BranchView> by lazy {
            if (target.branches.isEmpty()) {
                branchesByName(tree, recursive = false).values.toList()
                    .also { check(it.isNotEmpty()) { "в дереве нет ни одной ветки" } }
            } else {
                val missing = target.branches.filter { file.getBranch(tree, it) == null }
                check(missing.isEmpty()) {
                    "в дереве нет веток $missing. Ветки верхнего уровня: ${branchesByName(tree, recursive = false).keys}"
                }
                target.branches.map { file.getBranch(tree, it)!! }
            }
        }
    }

    private fun forEachTree(body: (Opened) -> Unit) {
        val failures = mutableListOf<String>()
        for (t in targets) {
            try {
                KRootFile.open(t.file.path).use { f -> body(Opened(t, f, f.getTree(t.treeKey))) }
            } catch (e: Throwable) {
                failures += "${t.label}: ${e.message}"
            }
        }
        if (failures.isNotEmpty()) {
            failures.forEach { println("[FileReadingTests] $it") }
            fail("${failures.size} из ${targets.size} деревьев с ошибками:\n" + failures.joinToString("\n"))
        }
    }

    private fun problemsOf(meta: Meta): Any? = meta["problems"]

    @Test
    fun toMetaDoesNotThrow() {
        val files = resourceFiles + listOfNotNull(externalFile)
        val failures = files.mapNotNull { file ->
            runCatching { KRootFile.open(file.path).use { it.toMeta() } }
                .exceptionOrNull()?.let { "${file.name}: $it" }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun everyBranchHasLeaf() = forEachTree { o ->
        val leafless = branchesByName(o.tree).values
            .filter { it.subBranches.isEmpty() && it.leaves.isEmpty() }
            .map { it.name }
        assertTrue(leafless.isEmpty(), "${leafless.size} конечных веток без листьев, например: ${leafless.take(10)}")
    }

    @Test
    fun basketsCoverAllEntries() = forEachTree { o ->
        val gaps = branchesByName(o.tree).values
            .filter { it.numEntries > 0 && it.totalBaskets > 0 }
            .mapNotNull { b ->
                val covered = b.basketEntryStop(b.totalBaskets - 1)
                if (covered >= b.numEntries) null
                else "${b.name}: [0, $covered) из ${b.numEntries}, встроенная корзина прочитана: ${b.embeddedBasket != null}"
            }
        assertTrue(gaps.isEmpty(), "${gaps.size} веток не покрывают все записи, например: ${gaps.take(5)}")
    }

    @Test
    fun eachBranchReadsSeparately() = forEachTree { o ->
        if (o.tree.numEntries == 0L) return@forEachTree
        val broken = o.branches.mapNotNull { b ->
            problemsOf(readBranchesData(o.tree, listOf(b), 0))?.let { "${b.name}: $it" }
        }
        assertTrue(broken.isEmpty(), "${broken.size} веток читаются с problems: ${broken.take(5)}")
    }

    @Test
    fun lastEntriesReadWithoutProblems() = forEachTree { o ->
        val n = o.tree.numEntries
        for (e in maxOf(0L, n - 3) until n) {
            val p = problemsOf(readBranchesData(o.tree, o.branches, e))
            assertNull(p, "запись $e: $p")
        }
    }

    @Test
    fun scanHasNoProblems() = forEachTree { o ->
        val problems = mutableListOf<String>()
        for (e in 0 until minOf(o.tree.numEntries, o.target.scanEntries)) {
            problemsOf(readBranchesData(o.tree, o.branches, e))?.let { problems += "запись $e: $it" }
            if (problems.size >= 3) break
        }
        assertTrue(problems.isEmpty(), problems.joinToString("; "))
    }

    @Test
    fun fileIsCollectableAfterClose() {
        val target = targets.first { t -> KRootFile.open(t.file.path).use { it.getTree(t.treeKey).numEntries > 0 } }
        val ref = openReadAndClose(target)
        repeat(20) {
            System.gc()
            if (ref.get() == null) return
            Thread.sleep(50)
        }
        fail("KRootFile не освободился после close(): где-то осталась глобальная ссылка")
    }

    private fun openReadAndClose(t: Target): WeakReference<KRootFile> {
        val f = KRootFile.open(t.file.path)
        val o = Opened(t, f, f.getTree(t.treeKey))
        readBranchesData(o.tree, o.branches, 0)
        f.close()
        return WeakReference(f)
    }
}
