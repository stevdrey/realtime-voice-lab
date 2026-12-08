module io.github.stevdrey.realtimevoicelab {
    requires javafx.controls;
    requires javafx.fxml;
    requires java.net.http;
    requires java.desktop;
    requires java.sql;
    requires org.xerial.sqlitejdbc;
    requires com.fasterxml.jackson.core;
    requires com.fasterxml.jackson.databind;
    requires com.microsoft.onnxruntime;
    requires ai.djl.tokenizers;
    requires org.slf4j;
    requires org.apache.pdfbox;
    // PDFBox is an automatic module and does not declare its named logging dependency.
    requires org.apache.commons.logging;

    exports io.github.stevdrey.realtimevoicelab.ui to javafx.graphics;
    opens io.github.stevdrey.realtimevoicelab.ui to javafx.fxml;
    opens io.github.stevdrey.realtimevoicelab.ui.theme to com.fasterxml.jackson.databind;
    opens io.github.stevdrey.realtimevoicelab.story to com.fasterxml.jackson.databind;
}
