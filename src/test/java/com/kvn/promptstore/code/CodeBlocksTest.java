package com.kvn.promptstore.code;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import com.kvn.promptstore.code.CodeBlocks.Block;

/**
 * The code library reads fenced code blocks out of saved answers the way the answer view draws them (markdown.js): 3+
 * backticks or tildes, a language label, unclosed fences running to the end. The code itself is kept exactly.
 */
class CodeBlocksTest {

    @Test
    void findsFencedBlocksInOrderWithTheirLanguage() {
        assertThat(CodeBlocks.extract("Intro\n```python\nprint(1)\n```\ntext\n~~~bash\nls -la\n~~~\n"))
                .containsExactly(new Block(1, "python", "print(1)", 1), new Block(2, "shell", "ls -la", 1));
    }

    @Test
    void keepsTheCodeExactly() {
        String code = "func main() {\n\tfmt.Println(\"hi\")  \n\n    // done\n}";
        assertThat(CodeBlocks.extract("```go\n" + code + "\n```")).containsExactly(new Block(1, "go", code, 5));
    }

    @Test
    void readsAnswersWithWindowsLineEndings() {
        assertThat(CodeBlocks.extract("Try:\r\n```js\r\nlet a = 1;\r\nlet b = 2;\r\n```\r\n"))
                .containsExactly(new Block(1, "javascript", "let a = 1;\nlet b = 2;", 2));
    }

    @Test
    void fencesInsideListsLoseTheListIndentOnly() {
        assertThat(CodeBlocks.extract("1. Install:\n   ```bash\n   npm install\n     --save-dev\n   ```\n2. Done"))
                .containsExactly(new Block(1, "shell", "npm install\n  --save-dev", 2));
    }

    @Test
    void aLongerFenceKeepsShorterFencesAsCode() {
        assertThat(CodeBlocks.extract("````markdown\n```js\nx\n```\n````\n"))
                .containsExactly(new Block(1, "markdown", "```js\nx\n```", 3));
    }

    @Test
    void aTildeFenceClosesOnlyWithTildes() {
        assertThat(CodeBlocks.extract("~~~\na\n```\nb\n~~~")).containsExactly(new Block(1, "text", "a\n```\nb", 3));
    }

    @Test
    void anUnclosedFenceRunsToTheEnd() {
        assertThat(CodeBlocks.extract("```sql\nselect 1;\nselect 2;"))
                .containsExactly(new Block(1, "sql", "select 1;\nselect 2;", 2));
    }

    @Test
    void backticksWithBackticksAfterThemAreNotAFence() {
        assertThat(CodeBlocks.extract("```inline``` code, not a block\nmore text")).isEmpty();
    }

    @Test
    void blankBlocksAreSkippedButKeepTheirPlace() {
        // positions follow the code blocks the answer view draws, so the library can point at the right one
        assertThat(CodeBlocks.extract("```\n\n```\n```py\nx = 1\n```"))
                .containsExactly(new Block(2, "python", "x = 1", 1));
    }

    @Test
    void noAnswerHasNoCode() {
        assertThat(CodeBlocks.extract(null)).isEmpty();
        assertThat(CodeBlocks.extract("")).isEmpty();
        assertThat(CodeBlocks.extract("Just words, `inline` code and no blocks.")).isEmpty();
    }

    @Test
    void anAnswerKeepsAtMostFiveHundredBlocks() {
        String answer = "```sh\necho hi\n```\n".repeat(600);
        List<Block> blocks = CodeBlocks.extract(answer);
        assertThat(blocks).hasSize(CodeBlocks.MAX_BLOCKS);
        assertThat(blocks.getLast().position()).isEqualTo(CodeBlocks.MAX_BLOCKS);
    }

    @Test
    void languageLabelsShareOneNamePerLanguage() {
        assertThat(List.of("py", "Python3", "python")).allMatch(l -> CodeBlocks.language(l).equals("python"));
        assertThat(List.of("sh", "bash", "zsh", "console", "shell")).allMatch(l -> CodeBlocks.language(l).equals("shell"));
        assertThat(List.of("ps1", "pwsh", "PowerShell")).allMatch(l -> CodeBlocks.language(l).equals("powershell"));
        assertThat(List.of("js", "jsx", "node", "JavaScript")).allMatch(l -> CodeBlocks.language(l).equals("javascript"));
        assertThat(List.of("ts", "tsx")).allMatch(l -> CodeBlocks.language(l).equals("typescript"));
        assertThat(List.of("yml", "yaml")).allMatch(l -> CodeBlocks.language(l).equals("yaml"));
        assertThat(List.of("c++", "cpp", "cxx")).allMatch(l -> CodeBlocks.language(l).equals("cpp"));
        assertThat(List.of("c#", "cs", "csharp")).allMatch(l -> CodeBlocks.language(l).equals("csharp"));
        assertThat(List.of("golang", "go")).allMatch(l -> CodeBlocks.language(l).equals("go"));
        assertThat(List.of("psql", "postgresql", "mysql", "SQL")).allMatch(l -> CodeBlocks.language(l).equals("sql"));
        assertThat(java.util.Arrays.asList("", "  ", null, "text", "txt", "plaintext", "plain"))
                .allMatch(l -> CodeBlocks.language(l).equals("text"));
    }

    @Test
    void theLanguageIsTheFirstWordOfTheLabelInLowerCase() {
        assertThat(CodeBlocks.language("python title=\"app.py\"")).isEqualTo("python");
        assertThat(CodeBlocks.language("Mermaid")).isEqualTo("mermaid");
        assertThat(CodeBlocks.language("py<b>")).isEqualTo("pyb");
        assertThat(CodeBlocks.language("x".repeat(100))).hasSize(CodeBlocks.MAX_LANGUAGE);
    }
}
