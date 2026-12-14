package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.workbench.PythonSyntax.LineState;
import dev.vitruvius.editor.workbench.PythonSyntax.LineTokens;
import dev.vitruvius.editor.workbench.PythonSyntax.Span;
import dev.vitruvius.editor.workbench.PythonSyntax.TokenKind;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PythonSyntaxTest {
    private static TokenKind kindOf(String line, String token) {
        return kindOf(line, token, LineState.NORMAL);
    }

    private static TokenKind kindOf(String line, String token, LineState state) {
        int idx = line.indexOf(token);
        assertTrue(idx >= 0, "Missing '" + token + "' in: " + line);
        LineTokens lt = PythonSyntax.tokenizeLine(line, state);
        for (Span sp : lt.spans()) {
            if (idx >= sp.start() && idx < sp.end()) return sp.kind();
        }
        fail("No span covering '" + token + "' in: " + line);
        return TokenKind.PLAIN;
    }

    @Test void highlightsKeywordsBuiltinsMethodsFunctionsAndNumbers() {
        String line = "def build_arch(r=12.5, s=0xFF): geo.set(0, 1, 2, \"minecraft:stone_bricks\") # wall";
        assertEquals(TokenKind.KEYWORD, kindOf(line, "def"));
        assertEquals(TokenKind.FUNCTION, kindOf(line, "build_arch"));
        assertEquals(TokenKind.NUMBER, kindOf(line, "12.5"));
        assertEquals(TokenKind.NUMBER, kindOf(line, "0xFF"));
        assertEquals(TokenKind.BUILTIN, kindOf(line, "geo"));
        assertEquals(TokenKind.METHOD, kindOf(line, "set"));
        assertEquals(TokenKind.BLOCK_ID, kindOf(line, "\"minecraft:stone_bricks\""));
        assertEquals(TokenKind.COMMENT, kindOf(line, "# wall"));
    }

    @Test void highlightsFStringExpressionsAndRegularStrings() {
        String line = "s = f\"block={name} count={n + 1}\" + 'plain'";
        assertEquals(TokenKind.STRING, kindOf(line, "block="));
        assertEquals(TokenKind.FSTRING_EXPR, kindOf(line, "{name}"));
        assertEquals(TokenKind.FSTRING_EXPR, kindOf(line, "{n + 1}"));
        assertEquals(TokenKind.STRING, kindOf(line, "'plain'"));
    }

    @Test void tracksMultilineTripleQuotedStrings() {
        LineTokens l1 = PythonSyntax.tokenizeLine("doc = \"\"\"hello", LineState.NORMAL);
        assertEquals(LineState.TRIPLE_DOUBLE, l1.endState());
        LineTokens l2 = PythonSyntax.tokenizeLine("def not_a_keyword", l1.endState());
        assertEquals(LineState.TRIPLE_DOUBLE, l2.endState());
        assertEquals(TokenKind.STRING, l2.spans().getFirst().kind());
        LineTokens l3 = PythonSyntax.tokenizeLine("end\"\"\" + str(1)", l2.endState());
        assertEquals(LineState.NORMAL, l3.endState());
        assertEquals(TokenKind.BUILTIN, kindOf("end\"\"\" + str(1)", "str", l2.endState()));
    }

    @Test void highlightsDecoratorsAndMathConstants() {
        assertEquals(TokenKind.DECORATOR, kindOf("@helper", "@helper"));
        assertEquals(TokenKind.BUILTIN, kindOf("x = math.pi", "pi"));
        assertEquals(TokenKind.METHOD, kindOf("x = math.sin(a)", "sin"));
        assertEquals(TokenKind.FUNCTION, kindOf("y = my_fn(1)", "my_fn"));
    }

    @Test void bracketMatchingSkipsStringsAndComments() {
        String code = "foo(\"(not a paren)\", [1, 2]) # )\nbar()";
        int closeOuter = code.indexOf("])") + 1;
        assertEquals(closeOuter, PythonSyntax.findMatchingBracket(code, code.indexOf('(')));
        assertEquals(code.indexOf('('), PythonSyntax.findMatchingBracket(code, closeOuter + 1));
        assertEquals(code.indexOf(']'), PythonSyntax.findMatchingBracket(code, code.indexOf('[')));
        // Inside string: no bracket match
        int insideString = code.indexOf("(not");
        assertEquals(-1, PythonSyntax.findMatchingBracket(code, insideString));
    }
}
