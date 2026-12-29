package com.mipatrimonio.app.data.importer.investments

import android.util.Xml
import org.xmlpull.v1.XmlPullParser

internal fun parseWorkbookXml(bytes: ByteArray, visitor: WorkbookVisitor) {
    val xml = Xml.newPullParser()
    xml.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    xml.setInput(bytes.inputStream(), null)
    while (true) {
        when (xml.nextToken()) {
            XmlPullParser.DOCDECL -> throw InvalidWorkbook()
            XmlPullParser.START_TAG -> visitor.start(xml.name) { name ->
                (0 until xml.attributeCount).firstOrNull { xml.getAttributeName(it) == name }
                    ?.let { xml.getAttributeValue(it) }
            }
            XmlPullParser.END_TAG -> visitor.end(xml.name)
            XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF,
            XmlPullParser.IGNORABLE_WHITESPACE -> visitor.text(xml.text ?: throw InvalidWorkbook())
            XmlPullParser.END_DOCUMENT -> return
        }
    }
}
