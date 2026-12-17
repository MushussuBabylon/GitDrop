package com.mushussubabylon.gitdropuploader

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Reads the strings.xml of a language straight from the sources, so the tests can check every translation. */
object TestResources {

    fun resDir(): File = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    /** name -> text of every <string> of res/values (code null) or res/values-[code], as written in the file. */
    fun strings(code: String?): Map<String, String> {
        val file = File(resDir(), if (code == null) "values/strings.xml" else "values-$code/strings.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val out = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            out[n.attributes.getNamedItem("name").nodeValue] = n.textContent
        }
        return out
    }

    /** The languages the app offers, apart from English. */
    fun codes(): List<String> = LanguageSettings.all.map { it.code }.filter { it != "en" }
}
