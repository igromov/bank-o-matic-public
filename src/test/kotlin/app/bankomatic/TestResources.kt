package app.bankomatic

object TestResources {

    /** Синтетические файлы банков из `src/test/resources/fixtures/` — без реальных данных. */
    fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.classLoader.getResourceAsStream("fixtures/$name")) { "Нет фикстуры $name" }
            .use { it.readBytes() }
}
