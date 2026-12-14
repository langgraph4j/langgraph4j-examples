//REPOS mavenlocal,mavencentral
//DEPS org.bsc.langgraph4j:langgraph4j-bom:2.0-SNAPSHOT@pom
//DEPS org.bsc.langgraph4j:2nd-brain-okf:1.0.0-SNAPSHOT
//SOURCES org/bsc/langgraph4j/second_brain/AgentTest.java

import org.bsc.langgraph4j.second_brain.tool.ArticleTool;

public class JbArticleToolApp {

    public static void main(String[] args) throws Exception {

        var app = new JbArticleToolApp();

        app.start();
    }


    void start() throws Exception {

        final var tool = new ArticleTool();

        final var content = tool.readArticle("https://docs.oracle.com/en/database/oracle/oracle-database/26/aintg/langgraph-oracledb-integration-guide/langgraph-java.html#GUID-LANGGRAPH-JAVA-CONTENTS");

        System.out.println( content );
    }


}

