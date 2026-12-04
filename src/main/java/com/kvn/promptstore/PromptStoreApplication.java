package com.kvn.promptstore;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import com.kvn.promptstore.setup.SetupCli;
import com.kvn.promptstore.setup.StdioBridge;

@SpringBootApplication
public class PromptStoreApplication {

    public static void main(String[] args) {
        if (SetupCli.handles(args)) { // installer tasks: "java -jar prompt-store.war setup …", no server
            System.exit(SetupCli.run(args, System.out, System.err));
        }
        if (StdioBridge.handles(args)) { // Claude Desktop: "java -jar prompt-store.war mcp-stdio", talks to the running app
            System.exit(StdioBridge.run(args, System.in, System.out, System.err));
        }
        SpringApplication.run(PromptStoreApplication.class, args);
    }

}
