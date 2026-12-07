/*
 * Prompt Backup — math in AI answers, drawn as MathML (dependency-free).
 *
 * ChatGPT writes math as \( … \) and \[ … \], Claude and Gemini as $ … $ and $$ … $$. markdown.js finds those and asks
 * toMathML(tex, {display}) for MathML, which the browser draws itself (Chrome and Edge 109+, Firefox, Safari): no
 * library, nothing downloaded, so the page stays offline. It reads the LaTeX that AI answers use: letters, numbers,
 * Greek, operators, relations and arrows; fractions, roots, sub- and superscripts and primes; sums, products and
 * integrals with their limits (under and over in a display formula, beside in a line, as TeX does); functions (sin, log,
 * lim, max …, \operatorname); \text; the math letters of \mathbb, \mathbf, \mathcal, \mathrm …; accents; \left \right
 * and sized delimiters; matrices, cases, aligned equations and arrays; \boxed, \binom, \overbrace, \underbrace, spaces.
 * Anything else, a broken formula, one longer than MAX_TEX characters or nested deeper than MAX_DEPTH comes back as null:
 * the page then shows the formula as it was written instead of a wrong drawing.
 *
 * Output: only the tags math, mrow, mi, mn, mo, mtext, mspace, msub, msup, msubsup, munder, mover, munderover, mfrac,
 * msqrt, mroot, mtable, mtr, mtd and mstyle, with fixed attributes; every piece of text is escaped.
 *
 * Browser: a classic script exposing window.PromptBackupMath. Node: module.exports (scripts/test-markdown.js).
 */
(function (root) {
    'use strict';

    const MAX_TEX = 4000;
    const MAX_DEPTH = 60;
    const FN = `<mo>${String.fromCharCode(0x2061)}</mo>`; // "function application", between sin and its argument
    const NBSP = String.fromCharCode(0xa0);
    const NO = new Error('not drawn');

    const ESC = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
    const esc = value => String(value).replace(/[&<>"']/g, c => ESC[c]);

    /** "name char name char …" → Map(name → char). */
    function table(spec) {
        const map = new Map();
        const parts = spec.trim().split(/\s+/);
        for (let i = 0; i + 1 < parts.length; i += 2) map.set(parts[i], parts[i + 1]);
        return map;
    }

    const GREEK = table(`alpha α beta β gamma γ delta δ epsilon ϵ varepsilon ε zeta ζ eta η theta θ vartheta ϑ iota ι
        kappa κ varkappa ϰ lambda λ mu μ nu ν xi ξ omicron ο pi π varpi ϖ rho ρ varrho ϱ sigma σ varsigma ς tau τ
        upsilon υ phi ϕ varphi φ chi χ psi ψ omega ω Gamma Γ Delta Δ Theta Θ Lambda Λ Xi Ξ Pi Π Sigma Σ Upsilon Υ Phi Φ
        Psi Ψ Omega Ω`);
    // identifiers that are symbols; the first three stay upright
    const SYMBOL_MI = table(`infty ∞ emptyset ∅ varnothing ∅ nabla ∇ partial ∂ aleph ℵ beth ℶ hbar ℏ hslash ℏ ell ℓ
        wp ℘ Re ℜ Im ℑ imath ı jmath ȷ mho ℧ complement ∁ eth ð`);
    const UPRIGHT_MI = new Set(['∞', '∅', '∇']);
    const OPERATORS = table(`pm ± mp ∓ times × div ÷ cdot ⋅ cdotp ⋅ ast ∗ star ⋆ circ ∘ bullet ∙ oplus ⊕ ominus ⊖
        otimes ⊗ oslash ⊘ odot ⊙ setminus ∖ smallsetminus ∖ wedge ∧ land ∧ vee ∨ lor ∨ cap ∩ cup ∪ sqcap ⊓ sqcup ⊔
        uplus ⊎ amalg ⨿ dagger † ddagger ‡ dag † ddag ‡ wr ≀ diamond ⋄ triangleleft ◃ triangleright ▹ bigtriangleup △
        bigtriangledown ▽ neg ¬ lnot ¬
        leq ≤ le ≤ geq ≥ ge ≥ leqslant ⩽ geqslant ⩾ neq ≠ ne ≠ approx ≈ approxeq ≊ equiv ≡ sim ∼ simeq ≃ cong ≅
        propto ∝ ll ≪ gg ≫ lll ⋘ ggg ⋙ prec ≺ succ ≻ preceq ⪯ succeq ⪰ in ∈ notin ∉ ni ∋ owns ∋ subset ⊂ subseteq ⊆
        supset ⊃ supseteq ⊇ subsetneq ⊊ supsetneq ⊋ sqsubset ⊏ sqsupset ⊐ sqsubseteq ⊑ sqsupseteq ⊒ perp ⊥
        parallel ∥ nparallel ∦ mid ∣ nmid ∤ asymp ≍ doteq ≐ coloneqq ≔ eqqcolon ≕ triangleq ≜ vdash ⊢ dashv ⊣
        models ⊨ vDash ⊨ bowtie ⋈ smile ⌣ frown ⌢ lesssim ≲ gtrsim ≳ lessgtr ≶ gtrless ≷
        to → rightarrow → leftarrow ← gets ← leftrightarrow ↔ Rightarrow ⇒ Leftarrow ⇐ Leftrightarrow ⇔ implies ⟹
        impliedby ⟸ iff ⟺ longrightarrow ⟶ longleftarrow ⟵ longleftrightarrow ⟷ Longrightarrow ⟹ Longleftarrow ⟸
        Longleftrightarrow ⟺ mapsto ↦ longmapsto ⟼ hookrightarrow ↪ hookleftarrow ↩ uparrow ↑ downarrow ↓
        updownarrow ↕ Uparrow ⇑ Downarrow ⇓ Updownarrow ⇕ nearrow ↗ searrow ↘ swarrow ↙ nwarrow ↖
        rightleftharpoons ⇌ leftrightharpoons ⇋ rightharpoonup ⇀ rightharpoondown ⇁ leftharpoonup ↼
        leftharpoondown ↽ leadsto ⇝ twoheadrightarrow ↠ rightrightarrows ⇉ leftleftarrows ⇇ circlearrowleft ↺
        circlearrowright ↻ curvearrowright ↷
        colon : ldots … dots … dotsc … dotso … cdots ⋯ dotsb ⋯ dotsm ⋯ dotsi ⋯ vdots ⋮ ddots ⋱ forall ∀ exists ∃
        nexists ∄ therefore ∴ because ∵ angle ∠ measuredangle ∡ triangle △ square □ Box □ blacksquare ■ checkmark ✓
        prime ′ backprime ‵ S § P ¶ lozenge ◊ bigstar ★ clubsuit ♣ diamondsuit ♢ heartsuit ♡ spadesuit ♠ flat ♭
        natural ♮ sharp ♯ top ⊤ bot ⊥ surd √ degree °`);
    // drawn at their size, as TeX does without \left and \right
    const FENCES = table(`{ { } } | ‖ lbrace { rbrace } lbrack [ rbrack ] langle ⟨ rangle ⟩ lfloor ⌊ rfloor ⌋ lceil ⌈
        rceil ⌉ vert | Vert ‖ lvert | rvert | lVert ‖ rVert ‖ backslash \\`);
    const OPEN_FENCES = new Set(['{', 'lbrace', 'lbrack', 'langle', 'lfloor', 'lceil', 'lvert', 'lVert']);
    const FENCE_CHARS = new Set(['(', ')', '[', ']']);
    // ordinary characters in TeX, with no space around them (a browser would space |x| as | x |)
    const BARS = new Set(['|', '‖', '/', '\\']);
    const SIGNS = new Set(['+', '−', '±', '∓']); // a sign when it opens a formula or follows an operator: −1 after =
    const THIN = '<mspace width="0.1667em"/>';
    const DELIMITER_CHARS = { '(': '(', ')': ')', '[': '[', ']': ']', '|': '|', '/': '/', '<': '⟨', '>': '⟩', '.': '' };
    const ARROW_DELIMITERS = table('uparrow ↑ downarrow ↓ updownarrow ↕ Uparrow ⇑ Downarrow ⇓ Updownarrow ⇕');
    const BIG_OPERATORS = table(`sum ∑ prod ∏ coprod ∐ bigcup ⋃ bigcap ⋂ bigvee ⋁ bigwedge ⋀ bigoplus ⨁ bigotimes ⨂
        bigodot ⨀ biguplus ⨄ bigsqcup ⨆`);
    const INTEGRALS = table('int ∫ iint ∬ iiint ∭ oint ∮ oiint ∯ oiiint ∰');
    const LIMIT_NAMES = { lim: 'lim', liminf: 'lim inf', limsup: 'lim sup', max: 'max', min: 'min', sup: 'sup',
        inf: 'inf', det: 'det', gcd: 'gcd', Pr: 'Pr' };
    const FUNCTIONS = new Set(['sin', 'cos', 'tan', 'cot', 'sec', 'csc', 'arcsin', 'arccos', 'arctan', 'sinh', 'cosh',
        'tanh', 'coth', 'sech', 'csch', 'log', 'ln', 'lg', 'exp', 'deg', 'dim', 'ker', 'arg', 'hom']);
    const SPACES = { ',': '0.1667em', ':': '0.2222em', '>': '0.2222em', ';': '0.2778em', '!': '-0.1667em',
        quad: '1em', qquad: '2em', enspace: '0.5em', thinspace: '0.1667em', medspace: '0.2222em',
        thickspace: '0.2778em', negthinspace: '-0.1667em', negmedspace: '-0.2222em', negthickspace: '-0.2778em' };
    const ESCAPED = { '%': '%', $: '$', '#': '#', '&': '&', _: '_' };
    const ACCENTS = { hat: ['^', false], widehat: ['^', true], check: ['ˇ', false], tilde: ['~', false],
        widetilde: ['~', true], acute: ['´', false], grave: ['`', false], dot: ['˙', false], ddot: ['¨', false],
        breve: ['˘', false], bar: ['¯', false], vec: ['→', false], mathring: ['˚', false], overline: ['‾', true],
        overrightarrow: ['→', true], overleftarrow: ['←', true], overleftrightarrow: ['↔', true] };
    const NOT = table(`= ≠ < ≮ > ≯ in ∉ ni ∌ subset ⊄ supset ⊅ subseteq ⊈ supseteq ⊉ equiv ≢ sim ≁ approx ≉ cong ≇
        leq ≰ le ≰ geq ≱ ge ≱ mid ∤ parallel ∦ exists ∄`);
    // \big( … sizes as KaTeX draws them
    const SIZES = { big: '1.2em', Big: '1.623em', bigg: '2.047em', Bigg: '2.470em' };
    const STYLE_SWITCH = { displaystyle: ['display', 'true', '0'], textstyle: ['text', 'false', '0'],
        scriptstyle: ['script', 'false', '1'], scriptscriptstyle: ['script', 'false', '2'] };
    const STOPS = new Set(['\\', 'cr', 'end', 'right', 'middle']);
    const PRIMES = ['', '′', '″', '‴', '⁗'];

    // environments: their fences, how their columns align, whether their cells are in display style
    const ENVIRONMENTS = {
        matrix: {}, smallmatrix: {}, pmatrix: { open: '(', close: ')' }, bmatrix: { open: '[', close: ']' },
        Bmatrix: { open: '{', close: '}' }, vmatrix: { open: '|', close: '|' }, Vmatrix: { open: '‖', close: '‖' },
        cases: { open: '{', align: 'left', cls: 'tex-cases' }, dcases: { open: '{', align: 'left', cls: 'tex-cases', display: true },
        rcases: { close: '}', align: 'left', cls: 'tex-cases' },
        aligned: { align: 'pairs', cls: 'tex-align', display: true }, align: { align: 'pairs', cls: 'tex-align', display: true },
        'align*': { align: 'pairs', cls: 'tex-align', display: true }, split: { align: 'pairs', cls: 'tex-align', display: true },
        alignat: { align: 'pairs', cls: 'tex-align', display: true, skip: true },
        'alignat*': { align: 'pairs', cls: 'tex-align', display: true, skip: true },
        alignedat: { align: 'pairs', cls: 'tex-align', display: true, skip: true },
        gathered: { display: true }, gather: { display: true }, 'gather*': { display: true },
        array: { columns: true },
        equation: { single: true }, 'equation*': { single: true },
    };

    // ------------------------------------------------------------------------------------------- math letters
    // the Mathematical Alphanumeric Symbols of Unicode: where A, a and 0 start for each style, and the letters that
    // were in Unicode before (the block leaves holes for them)
    const LETTERS = {
        bold: [0x1D400, 0x1D41A, 0x1D7CE], italic: [0x1D434, 0x1D44E, null], 'bold-italic': [0x1D468, 0x1D482, 0x1D7CE],
        script: [0x1D49C, 0x1D4B6, null], fraktur: [0x1D504, 0x1D51E, null], 'double-struck': [0x1D538, 0x1D552, 0x1D7D8],
        'sans-serif': [0x1D5A0, 0x1D5BA, 0x1D7E2], monospace: [0x1D670, 0x1D68A, 0x1D7F6],
    };
    const HOLES = {
        italic: table('h ℎ'),
        script: table('B ℬ E ℰ F ℱ H ℋ I ℐ L ℒ M ℳ R ℛ e ℯ g ℊ o ℴ'),
        fraktur: table('C ℭ H ℌ I ℑ R ℜ Z ℨ'),
        'double-struck': table('C ℂ H ℍ N ℕ P ℙ Q ℚ R ℝ Z ℤ'),
    };
    const GREEK_CAPITALS = 'ΑΒΓΔΕΖΗΘΙΚΛΜΝΞΟΠΡϴΣΤΥΦΧΨΩ';
    const GREEK_SMALL = 'αβγδεζηθικλμνξοπρςστυφχψω∇∂ϵϑϰϕϱϖ'; // nabla and the variants follow ω in the block
    const GREEK_BOLD = [0x1D6A8, 0x1D6C2];
    const GREEK_BOLD_ITALIC = [0x1D71C, 0x1D736];

    /** A letter, digit or Greek letter in a font of \mathbb, \mathbf …; other characters as they are. */
    function styled(ch, font) {
        if (!font || font === 'normal') return ch;
        const hole = HOLES[font]?.get(ch);
        if (hole) return hole;
        const starts = LETTERS[font];
        const code = ch.codePointAt(0);
        if (starts && code >= 65 && code <= 90) return String.fromCodePoint(starts[0] + code - 65);
        if (starts && code >= 97 && code <= 122) return String.fromCodePoint(starts[1] + code - 97);
        if (starts && starts[2] && code >= 48 && code <= 57) return String.fromCodePoint(starts[2] + code - 48);
        if (font === 'bold' || font === 'bold-italic') {
            const capital = GREEK_CAPITALS.indexOf(ch);
            if (capital >= 0) return String.fromCodePoint(GREEK_BOLD[0] + capital); // TeX's bold capitals are upright
            const small = GREEK_SMALL.indexOf(ch);
            if (small >= 0) {
                // the block: capitals, nabla, the 25 small letters, then ∂ ϵ ϑ ϰ ϕ ϱ ϖ
                const at = small < 25 ? small : small === 25 ? -1 : small - 1;
                const base = (font === 'bold' ? GREEK_BOLD : GREEK_BOLD_ITALIC)[1];
                return String.fromCodePoint(base + at);
            }
        }
        return ch;
    }

    const FONTS = { mathbf: 'bold', mathit: 'italic', boldsymbol: 'bold-italic', bm: 'bold-italic', mathbb: 'double-struck',
        mathcal: 'script', mathscr: 'script', mathfrak: 'fraktur', mathsf: 'sans-serif', mathtt: 'monospace',
        mathrm: 'normal', mathup: 'normal', mathnormal: null };
    const TEXT_FONTS = { text: null, textrm: null, textnormal: null, textup: null, mbox: null, textbf: 'bold',
        textit: 'italic', textsf: 'sans-serif', texttt: 'monospace' };
    const ORD_COMMANDS = new Set(['frac', 'dfrac', 'tfrac', 'cfrac', 'sqrt', 'binom', 'dbinom', 'tbinom', 'boxed',
        'operatorname', 'underline', 'overbrace', 'underbrace', 'overset', 'underset', 'stackrel']);

    /** Whether the token starts an ordinary item (a letter, a number, a group, a fraction …): TeX puts a thin space
     * between a function name and one, as in sin x, but none before a parenthesis, as in sin(x). */
    function startsOrd(t) {
        if (!t) return false;
        if (t.t === 'letter' || t.t === 'num' || t.t === 'open') return true;
        if (t.t === 'char') return /[\p{L}\p{N}]/u.test(t.v);
        if (t.t !== 'cmd') return false;
        return GREEK.has(t.v) || SYMBOL_MI.has(t.v) || FUNCTIONS.has(t.v) || t.v in LIMIT_NAMES || ORD_COMMANDS.has(t.v)
            || t.v in FONTS || t.v in TEXT_FONTS || t.v in ACCENTS;
    }

    // ------------------------------------------------------------------------------------------------ tokens

    const NAME = /[A-Za-z]+/y;
    const NUMBER = /[0-9]+(?:\.[0-9]+)?/y;

    /** {t: 'cmd' | 'open' | 'close' | 'sup' | 'sub' | 'amp' | 'prime' | 'num' | 'letter' | 'char', v, at, end}. */
    function tokenize(src) {
        const tokens = [];
        let i = 0;
        const push = (t, v, length) => {
            tokens.push({ t, v, at: i, end: i + length });
            i += length;
        };
        while (i < src.length) {
            const c = src[i];
            if (c === '\\') {
                NAME.lastIndex = i + 1;
                const name = NAME.exec(src);
                if (name) {
                    push('cmd', name[0], 1 + name[0].length);
                } else if (i + 1 < src.length) {
                    const ch = String.fromCodePoint(src.codePointAt(i + 1));
                    push('cmd', /\s/.test(ch) ? ' ' : ch, 1 + ch.length);
                } else {
                    throw NO; // a lone backslash at the end
                }
            } else if (c === '{') push('open', c, 1);
            else if (c === '}') push('close', c, 1);
            else if (c === '^') push('sup', c, 1);
            else if (c === '_') push('sub', c, 1);
            else if (c === '&') push('amp', c, 1);
            else if (c === "'") push('prime', c, 1);
            else if (c === '~') push('cmd', ' ', 1);
            else if (/\s/.test(c)) i++;
            else if (c >= '0' && c <= '9') {
                NUMBER.lastIndex = i;
                const n = NUMBER.exec(src)[0];
                push('num', n, n.length);
            } else if (/[A-Za-z]/.test(c)) push('letter', c, 1);
            else if (c === ':' && src[i + 1] === '=') push('char', ':=', 2); // "is defined as": one operator
            else {
                const ch = String.fromCodePoint(src.codePointAt(i));
                if (ch === '#' || ch === '$') throw NO; // TeX's parameter sign, or the end of the formula
                push('char', ch, ch.length);
            }
        }
        return tokens;
    }

    // ------------------------------------------------------------------------------------------------ parser

    class Parser {
        constructor(src, display) {
            this.src = src;
            this.toks = tokenize(src);
            this.pos = 0;
            this.depth = 0;
            this.display = display;
            this.style = display ? 'display' : 'text';
            this.font = null;
        }

        peek() {
            return this.toks[this.pos];
        }

        next() {
            return this.toks[this.pos++];
        }

        enter() {
            if (++this.depth > MAX_DEPTH) throw NO;
        }

        /** Runs fn with the style (display, text or script) and font set, then puts them back. */
        with(style, font, fn) {
            const saved = [this.style, this.font];
            this.style = style ?? this.style;
            this.font = font === undefined ? this.font : font;
            try {
                return fn();
            } finally {
                [this.style, this.font] = saved;
            }
        }

        /** The style of a fraction's parts and of scripts, from the style around them. */
        smaller() {
            return this.style === 'display' ? 'text' : 'script';
        }

        /** The whole formula: one line, or several in a display formula (\\ between them, one centred column). */
        top() {
            const lines = [];
            for (;;) {
                lines.push(this.list());
                const t = this.next();
                if (!t) break;
                if (t.t === 'cmd' && (t.v === '\\' || t.v === 'cr') && this.display) {
                    this.skipRowSpacing(t);
                    continue;
                }
                throw NO; // a } without its {, an & or \end outside an environment, a line break in a line of text
            }
            while (lines.length > 1 && !lines[lines.length - 1].length) lines.pop(); // a trailing \\
            if (lines.length === 1) return lines[0].join('');
            return `<mtable>${lines.map(l => `<mtr><mtd>${l.join('')}</mtd></mtr>`).join('')}</mtable>`;
        }

        /**
         * Items up to a }, &, \\, \end, \right, \middle or the end ({@code stop}: also that character, e.g. "]"), spaced
         * as TeX spaces them where the browser would not: a thin space around a function name (i sin x), a sign drawn
         * close to what follows it (= −1, (−x).
         */
        list(stop) {
            this.enter();
            const items = [];
            let prev = null; // the class of the item before: 'ord', 'mo', 'open' or 'fn'; null at the start
            for (;;) {
                const t = this.peek();
                if (!t || t.t === 'close' || t.t === 'amp') break;
                if (t.t === 'cmd' && STOPS.has(t.v)) break;
                if (stop && t.t === 'char' && t.v === stop) break;
                if (t.t === 'cmd' && STYLE_SWITCH[t.v]) { // \displaystyle …: the rest of the group
                    this.next();
                    const [style, display, level] = STYLE_SWITCH[t.v];
                    const rest = this.with(style, undefined, () => this.list(stop));
                    items.push(`<mstyle displaystyle="${display}" scriptlevel="${level}">${rest.join('')}</mstyle>`);
                    break;
                }
                const a = this.atom();
                let ml = a.ml;
                if (a.cls === 'fn') {
                    if (prev === 'ord' || prev === 'fn') ml = THIN + ml;
                    if (startsOrd(this.peek())) ml += THIN;
                } else if (a.op && SIGNS.has(a.op) && (prev === null || prev === 'mo' || prev === 'open')) {
                    ml = `<mo form="prefix">${esc(a.op)}</mo>`;
                }
                items.push(ml);
                if (a.cls !== 'space') prev = a.cls;
            }
            this.depth--;
            return items;
        }

        /**
         * A base with its sub- and superscripts and primes; limits under and over where TeX puts them. {ml, cls, op}: cls
         * is how it is spaced ('ord', 'mo', 'open', 'fn' or 'space'), op the operator when it is a bare one.
         */
        atom() {
            const t = this.peek();
            const base = t.t === 'sup' || t.t === 'sub' || t.t === 'prime' ? { ml: '<mrow></mrow>', kind: 'ord' } : this.primary();
            let sub = null;
            let sup = null;
            let primes = 0;
            let limits = null;
            for (;;) {
                const s = this.peek();
                if (!s) break;
                if (s.t === 'cmd' && (s.v === 'limits' || s.v === 'nolimits')) {
                    this.next();
                    limits = s.v === 'limits';
                } else if (s.t === 'prime') {
                    if (sup !== null) throw NO;
                    this.next();
                    primes++;
                } else if (s.t === 'sup') {
                    if (sup !== null) throw NO;
                    this.next();
                    sup = this.with('script', undefined, () => this.arg());
                } else if (s.t === 'sub') {
                    if (sub !== null) throw NO;
                    this.next();
                    sub = this.with('script', undefined, () => this.arg());
                } else {
                    break;
                }
            }
            if (primes) {
                const mark = `<mo>${primes < PRIMES.length ? PRIMES[primes] : '′'.repeat(primes)}</mo>`;
                sup = sup === null ? mark : `<mrow>${mark}${sup}</mrow>`;
            }
            const after = base.kind === 'fn' ? FN : '';
            const cls = base.kind === 'fn' || base.kind === 'limit' ? 'fn' : base.cls ?? 'ord';
            if (sub === null && sup === null) return { ml: base.ml + after, cls, op: base.op };
            const under = limits ?? (base.kind === 'over' || base.kind === 'under'
                || ((base.kind === 'big' || base.kind === 'limit') && this.style === 'display'));
            const [both, low, high] = under ? ['munderover', 'munder', 'mover'] : ['msubsup', 'msub', 'msup'];
            let ml;
            if (sub !== null && sup !== null) ml = `<${both}>${base.ml}${sub}${sup}</${both}>`;
            else if (sub !== null) ml = `<${low}>${base.ml}${sub}</${low}>`;
            else ml = `<${high}>${base.ml}${sup}</${high}>`;
            return { ml: ml + after, cls: cls === 'open' ? 'ord' : cls };
        }

        /** One argument: a group, or a single token (one digit of a number), as TeX takes \frac12 or x^23. */
        arg() {
            const t = this.peek();
            if (!t || t.t === 'close' || t.t === 'amp' || t.t === 'sup' || t.t === 'sub') throw NO;
            if (t.t === 'cmd' && STOPS.has(t.v)) throw NO;
            if (t.t === 'num' && t.v.length > 1) {
                const digit = t.v[0];
                t.v = t.v.slice(1);
                return `<mn>${this.font ? styled(digit, this.font) : digit}</mn>`;
            }
            return this.primary().ml;
        }

        /** {…}: one item as it is, several in an mrow. */
        group() {
            const open = this.next();
            if (!open || open.t !== 'open') throw NO;
            const items = this.list();
            const close = this.next();
            if (!close || close.t !== 'close') throw NO;
            return items.length === 1 ? items[0] : `<mrow>${items.join('')}</mrow>`;
        }

        /** [ … ] after \sqrt or \xrightarrow: its MathML, or null when there is none. */
        optional() {
            const t = this.peek();
            if (!t || t.t !== 'char' || t.v !== '[') return null;
            this.next();
            const items = this.list(']');
            const close = this.next();
            if (!close || close.t !== 'char' || close.v !== ']') throw NO;
            return items.length === 1 ? items[0] : `<mrow>${items.join('')}</mrow>`;
        }

        /** {…} as the text it holds, as written (an environment's name, \text, \operatorname). */
        raw() {
            const open = this.next();
            if (!open || open.t !== 'open') throw NO;
            let depth = 1;
            for (;;) {
                const t = this.next();
                if (!t) throw NO;
                if (t.t === 'open') depth++;
                else if (t.t === 'close' && --depth === 0) return this.src.slice(open.end, t.at);
            }
        }

        /** After \\ in a table: a spacing such as [2pt] right after it is skipped. */
        skipRowSpacing(t) {
            const open = this.peek();
            if (!open || open.t !== 'char' || open.v !== '[' || open.at !== t.end) return;
            for (let k = this.pos + 1; k < this.toks.length && k < this.pos + 12; k++) {
                if (this.toks[k].t === 'char' && this.toks[k].v === ']') {
                    this.pos = k + 1;
                    return;
                }
            }
        }

        primary() {
            this.enter();
            const t = this.next();
            let out;
            switch (t.t) {
                case 'open':
                    this.pos--;
                    out = { ml: this.group(), kind: 'ord' };
                    break;
                case 'num':
                    out = { ml: `<mn>${this.font ? [...t.v].map(d => styled(d, this.font)).join('') : t.v}</mn>`, kind: 'ord' };
                    break;
                case 'letter':
                    out = { ml: this.letters(t.v), kind: 'ord' };
                    break;
                case 'char':
                    out = { ...this.character(t.v), kind: 'ord' };
                    break;
                case 'cmd':
                    out = this.command(t.v);
                    break;
                default:
                    throw NO;
            }
            this.depth--;
            return out;
        }

        /** A letter: italic by itself; in \mathrm a word of upright letters is one identifier. */
        letters(first) {
            if (this.font === 'normal') {
                let word = first;
                while (this.peek()?.t === 'letter') word += this.next().v;
                return word.length > 1 ? `<mi>${word}</mi>` : `<mi mathvariant="normal">${word}</mi>`;
            }
            if (this.font) {
                let word = styled(first, this.font);
                while (this.peek()?.t === 'letter') word += styled(this.next().v, this.font);
                return `<mi>${word}</mi>`;
            }
            return `<mi>${first}</mi>`;
        }

        /** A character that is not a letter or digit of ASCII: {ml, cls, op}. */
        character(ch) {
            if (BARS.has(ch)) return { ml: `<mo stretchy="false" lspace="0" rspace="0">${esc(ch)}</mo>`, cls: 'ord' };
            if (FENCE_CHARS.has(ch)) return { ml: `<mo stretchy="false">${esc(ch)}</mo>`, cls: ch === '(' || ch === '[' ? 'open' : 'ord' };
            if (/\p{L}/u.test(ch)) return { ml: `<mi>${esc(this.font ? styled(ch, this.font) : ch)}</mi>`, cls: 'ord' };
            if (/\p{N}/u.test(ch)) return { ml: `<mn>${esc(ch)}</mn>`, cls: 'ord' };
            const op = ch === '-' ? '−' : ch === '*' ? '∗' : ch;
            return { ml: `<mo>${esc(op)}</mo>`, cls: 'mo', op };
        }

        /** The delimiter after \left, \right, \middle or \big: its character ("" for "."). */
        delimiter() {
            const t = this.next();
            if (!t) throw NO;
            if (t.t === 'char' && t.v in DELIMITER_CHARS) return DELIMITER_CHARS[t.v];
            if (t.t === 'cmd' && FENCES.has(t.v)) return FENCES.get(t.v);
            if (t.t === 'cmd' && ARROW_DELIMITERS.has(t.v)) return ARROW_DELIMITERS.get(t.v);
            throw NO;
        }

        leftRight() {
            const fence = d => (d ? `<mo fence="true" stretchy="true">${esc(d)}</mo>` : '');
            let ml = fence(this.delimiter());
            for (;;) {
                ml += this.list().join('');
                const t = this.next();
                if (!t || t.t !== 'cmd') throw NO;
                if (t.v === 'middle') {
                    const d = this.delimiter();
                    ml += d ? `<mo stretchy="true">${esc(d)}</mo>` : '';
                } else if (t.v === 'right') {
                    ml += fence(this.delimiter());
                    return { ml: `<mrow>${ml}</mrow>`, kind: 'ord' };
                } else {
                    throw NO;
                }
            }
        }

        /** TeX's text mode: \% \$ \& \# \_ \{ \} are those characters, ~ and "\ " spaces; anything else is not drawn. */
        text(font) {
            const raw = this.raw();
            let out = '';
            for (let i = 0; i < raw.length; i++) {
                const c = raw[i];
                if (c === '\\') {
                    const n = raw[i + 1];
                    if (n !== undefined && '%$&#_{}'.includes(n)) out += n;
                    else if (n === ' ') out += ' ';
                    else throw NO;
                    i++;
                } else if (c === '$') {
                    throw NO;
                } else if (c === '~') {
                    out += NBSP;
                } else if (c !== '{' && c !== '}') {
                    out += font ? styled(c, font) : c;
                }
            }
            // the browser drops spaces at the ends of a token: keep them as non-breaking spaces
            out = out.replace(/[ \t\r\n]+/g, ' ').replace(/^ /, NBSP).replace(/ $/, NBSP);
            return `<mtext>${esc(out)}</mtext>`;
        }

        environment() {
            const name = this.raw().trim();
            const env = ENVIRONMENTS[name];
            if (!env) throw NO;
            let columns = null;
            if (env.columns) { // array{lcr}: how each column aligns
                columns = [...this.raw()].filter(c => 'lcr'.includes(c))
                    .map(c => ({ l: 'left', c: '', r: 'right' })[c]);
            }
            if (env.skip) this.raw(); // alignat{n}
            if (env.single) { // equation: the formula itself
                const items = this.with('display', undefined, () => this.list());
                const end = this.next();
                if (!end || end.t !== 'cmd' || end.v !== 'end' || this.raw().trim() !== name) throw NO;
                return { ml: items.length === 1 ? items[0] : `<mrow>${items.join('')}</mrow>`, kind: 'ord' };
            }
            const rows = [];
            let row = [];
            this.with(env.display ? 'display' : 'text', undefined, () => {
                for (;;) {
                    row.push(this.list());
                    const t = this.next();
                    if (!t) throw NO;
                    if (t.t === 'amp') continue;
                    if (t.t === 'cmd' && (t.v === '\\' || t.v === 'cr')) {
                        this.skipRowSpacing(t);
                        rows.push(row);
                        row = [];
                        continue;
                    }
                    if (t.t === 'cmd' && t.v === 'end' && this.raw().trim() === name) {
                        rows.push(row);
                        return;
                    }
                    throw NO;
                }
            });
            const last = rows[rows.length - 1];
            if (rows.length > 1 && last.length === 1 && !last[0].length) rows.pop(); // a trailing \\
            const align = k => (env.align === 'pairs' ? (k % 2 ? 'left' : 'right') : env.align ?? columns?.[k] ?? '');
            const body = rows.map(r => `<mtr>${r.map((cell, k) => {
                const a = align(k);
                return `<mtd${a ? ` columnalign="${a}"` : ''}>${cell.join('')}</mtd>`;
            }).join('')}</mtr>`).join('');
            const fence = d => (d ? `<mo fence="true" stretchy="true">${esc(d)}</mo>` : '');
            const tableMl = `<mtable${env.cls ? ` class="${env.cls}"` : ''}>${body}</mtable>`;
            if (!env.open && !env.close) return { ml: tableMl, kind: 'ord' };
            return { ml: `<mrow>${fence(env.open)}${tableMl}${fence(env.close)}</mrow>`, kind: 'ord' };
        }

        command(name) {
            const greek = GREEK.get(name);
            if (greek !== undefined) {
                if (this.font && this.font !== 'normal') return { ml: `<mi>${styled(greek, this.font)}</mi>`, kind: 'ord' };
                return { ml: /^[A-Z]/.test(name) ? `<mi mathvariant="normal">${greek}</mi>` : `<mi>${greek}</mi>`, kind: 'ord' };
            }
            const symbol = SYMBOL_MI.get(name);
            if (symbol !== undefined) {
                return { ml: UPRIGHT_MI.has(symbol) ? `<mi mathvariant="normal">${symbol}</mi>` : `<mi>${symbol}</mi>`, kind: 'ord' };
            }
            if (OPERATORS.has(name)) {
                const op = OPERATORS.get(name);
                return { ml: `<mo>${esc(op)}</mo>`, kind: 'ord', cls: 'mo', op };
            }
            if (FENCES.has(name)) {
                const ch = FENCES.get(name);
                const cls = OPEN_FENCES.has(name) ? 'open' : 'ord';
                return { ml: `<mo stretchy="false"${BARS.has(ch) ? ' lspace="0" rspace="0"' : ''}>${esc(ch)}</mo>`, kind: 'ord', cls };
            }
            if (BIG_OPERATORS.has(name)) return { ml: `<mo>${BIG_OPERATORS.get(name)}</mo>`, kind: 'big', cls: 'mo' };
            if (INTEGRALS.has(name)) return { ml: `<mo>${INTEGRALS.get(name)}</mo>`, kind: 'int', cls: 'mo' };
            if (LIMIT_NAMES[name]) return { ml: `<mi>${LIMIT_NAMES[name]}</mi>`, kind: 'limit' };
            if (FUNCTIONS.has(name)) return { ml: `<mi>${name}</mi>`, kind: 'fn' };
            if (SPACES[name]) return { ml: `<mspace width="${SPACES[name]}"/>`, kind: 'ord', cls: 'space' };
            if (name === ' ') return { ml: `<mtext>${NBSP}</mtext>`, kind: 'ord', cls: 'space' };
            if (ESCAPED[name]) return { ml: `<mo>${esc(ESCAPED[name])}</mo>`, kind: 'ord' };
            if (name in FONTS) {
                const font = FONTS[name];
                return { ml: this.with(undefined, font, () => this.arg()), kind: 'ord' };
            }
            if (name in TEXT_FONTS) return { ml: this.text(TEXT_FONTS[name]), kind: 'ord' };
            if (ACCENTS[name]) {
                const [mark, stretchy] = ACCENTS[name];
                return { ml: `<mover accent="true">${this.arg()}<mo stretchy="${stretchy}">${esc(mark)}</mo></mover>`, kind: 'ord' };
            }
            const size = SIZES[name.replace(/(?<=g)[lrm]$/, '')];
            if (size) return { ml: `<mo minsize="${size}" maxsize="${size}">${esc(this.delimiter())}</mo>`, kind: 'ord' };
            switch (name) {
                case 'frac': case 'dfrac': case 'tfrac': case 'cfrac': {
                    const style = name === 'dfrac' || name === 'cfrac' ? 'text' : name === 'tfrac' ? 'script' : this.smaller();
                    const num = this.with(style, undefined, () => this.arg());
                    const den = this.with(style, undefined, () => this.arg());
                    const frac = `<mfrac>${num}${den}</mfrac>`;
                    if (name === 'dfrac' || name === 'cfrac') return { ml: `<mstyle displaystyle="true" scriptlevel="0">${frac}</mstyle>`, kind: 'ord' };
                    if (name === 'tfrac') return { ml: `<mstyle displaystyle="false" scriptlevel="0">${frac}</mstyle>`, kind: 'ord' };
                    return { ml: frac, kind: 'ord' };
                }
                case 'binom': case 'dbinom': case 'tbinom': {
                    const style = this.smaller();
                    const n = this.with(style, undefined, () => this.arg());
                    const k = this.with(style, undefined, () => this.arg());
                    return { ml: '<mrow><mo fence="true" stretchy="true">(</mo>'
                        + `<mfrac linethickness="0">${n}${k}</mfrac><mo fence="true" stretchy="true">)</mo></mrow>`, kind: 'ord' };
                }
                case 'sqrt': {
                    const index = this.with('script', undefined, () => this.optional());
                    const radicand = this.arg();
                    return { ml: index === null ? `<msqrt>${radicand}</msqrt>` : `<mroot>${radicand}${index}</mroot>`, kind: 'ord' };
                }
                case 'operatorname': {
                    const star = this.peek()?.t === 'char' && this.peek().v === '*';
                    if (star) this.next();
                    const word = this.raw().replace(/\\[,;: ]|\s+/g, '');
                    if (!/^[A-Za-z]+$/.test(word)) throw NO;
                    return { ml: `<mi>${word}</mi>`, kind: star ? 'limit' : 'fn' };
                }
                case 'left':
                    return this.leftRight();
                case 'begin':
                    return this.environment();
                case 'underline':
                    return { ml: `<munder accentunder="true">${this.arg()}<mo stretchy="true">_</mo></munder>`, kind: 'ord' };
                case 'overbrace':
                    return { ml: `<mover>${this.arg()}<mo stretchy="true">⏞</mo></mover>`, kind: 'over' };
                case 'underbrace':
                    return { ml: `<munder>${this.arg()}<mo stretchy="true">⏟</mo></munder>`, kind: 'under' };
                case 'overset': case 'stackrel': {
                    const over = this.with('script', undefined, () => this.arg());
                    return { ml: `<mover>${this.arg()}${over}</mover>`, kind: 'ord' };
                }
                case 'underset': {
                    const under = this.with('script', undefined, () => this.arg());
                    return { ml: `<munder>${this.arg()}${under}</munder>`, kind: 'ord' };
                }
                case 'xrightarrow': case 'xleftarrow': {
                    const below = this.with('script', undefined, () => this.optional());
                    const above = this.with('script', undefined, () => this.arg());
                    const arrow = `<mo stretchy="true">${name === 'xrightarrow' ? '→' : '←'}</mo>`;
                    return { ml: below === null ? `<mover>${arrow}${above}</mover>` : `<munderover>${arrow}${below}${above}</munderover>`, kind: 'ord' };
                }
                case 'boxed':
                    return { ml: `<mrow class="tex-boxed">${this.arg()}</mrow>`, kind: 'ord' };
                case 'not': {
                    const t = this.next();
                    const negated = t && (t.t === 'char' || t.t === 'cmd') ? NOT.get(t.v) : undefined;
                    if (!negated) throw NO;
                    return { ml: `<mo>${esc(negated)}</mo>`, kind: 'ord' };
                }
                case 'bmod':
                    return { ml: '<mo>mod</mo>', kind: 'ord' };
                case 'mod':
                    return { ml: '<mspace width="1em"/><mi>mod</mi><mspace width="0.3333em"/>', kind: 'ord' };
                case 'pmod':
                    return { ml: `<mspace width="1em"/><mo stretchy="false">(</mo><mi>mod</mi><mspace width="0.3333em"/>${this.arg()}`
                        + '<mo stretchy="false">)</mo>', kind: 'ord' };
                case 'hspace': {
                    const m = /^\s*(\d+(?:\.\d+)?|\.\d+)\s*(em|ex|pt|mu)\s*$/.exec(this.raw());
                    if (!m) throw NO;
                    const width = m[2] === 'mu' ? `${(Number(m[1]) / 18).toFixed(4)}em` : `${m[1]}${m[2]}`;
                    return { ml: `<mspace width="${width}"/>`, kind: 'ord' };
                }
                case 'label':
                    this.raw();
                    return { ml: '', kind: 'ord' };
                case 'nonumber': case 'notag': case 'hline': case 'displaylimits': case 'nobreak': case 'allowbreak':
                    return { ml: '', kind: 'ord' };
                default:
                    throw NO;
            }
        }
    }

    /**
     * LaTeX → MathML: {@code <math>} (display="block" for a display formula) with the formula as its alttext; null for a
     * formula this does not draw.
     */
    function toMathML(tex, { display = false } = {}) {
        const source = String(tex ?? '');
        if (source.length > MAX_TEX || !source.trim()) return null;
        try {
            const body = new Parser(source, display).top();
            return `<math${display ? ' display="block"' : ''} alttext="${esc(source.trim())}">${body}</math>`;
        } catch {
            return null; // not drawn: the page shows the formula as it was written
        }
    }

    const api = { toMathML, MAX_TEX };
    root.PromptBackupMath = api;
    if (typeof module === 'object' && module.exports) module.exports = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
