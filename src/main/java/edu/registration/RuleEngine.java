package edu.registration;

import static edu.registration.Domain.*;

import edu.registration.dsl.RegistrationRulesBaseVisitor;
import edu.registration.dsl.RegistrationRulesLexer;
import edu.registration.dsl.RegistrationRulesParser;
import edu.registration.dsl.RegistrationRulesParser.*;
import org.antlr.v4.runtime.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** FR-DSL-01 to FR-DSL-09. Parse an immutable tree, type-check it, then interpret pure expressions. */
final class RuleEngine {
    enum Type { NUMBER, TEXT }
    private static final Map<String, Type> ATTRIBUTES = Map.ofEntries(
        Map.entry("student.cgpa", Type.NUMBER), Map.entry("student.credits_completed", Type.NUMBER),
        Map.entry("student.credits_this_term", Type.NUMBER), Map.entry("student.min_level", Type.NUMBER),
        Map.entry("student.remaining_electives", Type.NUMBER), Map.entry("student.dept", Type.TEXT),
        Map.entry("course.code", Type.TEXT), Map.entry("course.level", Type.NUMBER),
        Map.entry("course.credits", Type.NUMBER), Map.entry("course.type", Type.TEXT),
        Map.entry("course.dept", Type.TEXT), Map.entry("course.applicability", Type.TEXT),
        Map.entry("course.active", Type.TEXT), Map.entry("course.consent", Type.TEXT),
        Map.entry("offering.enrolled", Type.NUMBER), Map.entry("offering.capacity", Type.NUMBER),
        Map.entry("offering.status", Type.TEXT), Map.entry("term.id", Type.TEXT),
        Map.entry("policy.maxCredits", Type.NUMBER), Map.entry("policy.minCredits", Type.NUMBER),
        Map.entry("policy.lowCgpa", Type.NUMBER), Map.entry("policy.lowCgpaMaxCredits", Type.NUMBER),
        Map.entry("policy.thesisCredits", Type.NUMBER), Map.entry("policy.thesisCgpa", Type.NUMBER),
        Map.entry("policy.repeatGrade", Type.TEXT));

    record Location(int line, int column) {}
    record Outcome(Effect effect, Reason reason, String message, double boost) {}
    record Rule(String id, Kind kind, int priority, Expression expression, Outcome then, Outcome otherwise, Location at) {}
    record RuleSet(String version, List<Rule> rules) {
        RuleSet {
            rules = List.copyOf(rules);
            if (!valid(rules)) throw new IllegalArgumentException("Expected unique rule IDs");
            assert valid(rules);
        }
        private static boolean valid(List<Rule> rules) {
            return !rules.isEmpty() && rules.stream().map(Rule::id).distinct().count() == rules.size();
        }
    }
    record Diagnostic(int line, int column, String message) {}

    /** A validation failure that knows the exact token to blame, so diagnostics point at the right column. */
    private static final class AtToken extends IllegalArgumentException {
        final transient Token token;
        AtToken(Token token, String message) { super(message); this.token = token; }
    }
    static final int MIN_PRIORITY = -1000;
    static final int MAX_PRIORITY = 1000;
    static final class InvalidPolicy extends IllegalArgumentException {
        final List<Diagnostic> diagnostics;
        InvalidPolicy(List<Diagnostic> diagnostics) {
            super("Rule validation failed.");
            this.diagnostics = List.copyOf(diagnostics);
        }
    }

    sealed interface Expression permits Not, Binary, Compare, Call {}
    record Not(Expression expression) implements Expression {}
    record Binary(Expression left, Expression right, boolean and) implements Expression {}
    record Compare(Value left, Value right, String operator) implements Expression {}
    record Call(String name, List<Value> args) implements Expression {
        Call { args = List.copyOf(args); }
    }
    sealed interface Value permits Literal, Attribute, Addition {}
    record Literal(Object value) implements Value {}
    record Attribute(String name) implements Value {}
    record Addition(Value left, Value right) implements Value {}

    /**
     * Parses DSL source with the ANTLR grammar, builds the immutable AST with a visitor, and type-checks it.
     *
     * <p><b>Requires:</b> {@code source} and {@code version} are non-null.
     * <b>Ensures:</b> syntax errors never escape as unchecked crashes; rule IDs are unique; PRIORITY is within [-1000, 1000].
     *
     * @param source policy text (grammar {@code RegistrationRules.g4})
     * @param version label stored with the rule set
     * @return immutable rule set ordered by descending priority
     * @throws InvalidPolicy carrying every syntax or semantic diagnostic with line and column; the caller keeps running
     */
    RuleSet parse(String source, String version) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        BaseErrorListener capture = new BaseErrorListener() {
            @Override public void syntaxError(Recognizer<?, ?> recognizer, Object symbol, int line, int column,
                                              String message, RecognitionException error) {
                diagnostics.add(new Diagnostic(line, column + 1, message));
            }
        };
        var lexer = new RegistrationRulesLexer(CharStreams.fromString(source));
        lexer.removeErrorListeners();
        lexer.addErrorListener(capture);
        var parser = new RegistrationRulesParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.addErrorListener(capture);
        PolicyContext tree = parser.policy();
        if (!diagnostics.isEmpty()) throw new InvalidPolicy(diagnostics);

        var visitor = new AstBuilder();
        List<Rule> rules = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (RuleDeclContext item : tree.ruleDecl()) {
            try {
                Rule rule = (Rule) visitor.visit(item);
                if (!ids.add(rule.id())) throw new IllegalArgumentException("Duplicate rule ID " + rule.id());
                validate(rule.expression());
                validate(rule.kind(), rule.then());
                if (rule.otherwise() != null) validate(rule.kind(), rule.otherwise());
                rules.add(rule);
            } catch (IllegalArgumentException problem) {
                Token token = problem instanceof AtToken located ? located.token : item.getStart();
                diagnostics.add(new Diagnostic(token.getLine(), token.getCharPositionInLine() + 1, problem.getMessage()));
            }
        }
        if (!diagnostics.isEmpty()) throw new InvalidPolicy(diagnostics);
        rules.sort(Comparator.comparingInt(Rule::priority).reversed());
        return new RuleSet(version, rules);
    }

    /**
     * Interprets the AST against one frozen context (code as data).
     *
     * <p><b>Requires:</b> all attributes referenced by the rules are present in {@code context.attributes()}.
     * <b>Ensures:</b> pure: no input is modified and the same inputs give the same outcomes; thread-safe.
     *
     * @param rules parsed rule set
     * @param context immutable snapshot, whose attribute map covers every attribute the rules read
     * @param resolver transcript and prerequisite lookup
     * @return outcome of every rule that fired, in rule order
     */
    List<Outcome> evaluate(RuleSet rules, EvaluationContext context, Prerequisites resolver) {
        var interpreter = new Interpreter(context, resolver);
        List<Outcome> outcomes = new ArrayList<>();
        for (Rule rule : rules.rules()) {
            Outcome outcome = interpreter.test(rule.expression()) ? rule.then() : rule.otherwise();
            if (outcome != null) outcomes.add(outcome);
        }
        return List.copyOf(outcomes);
    }

    private static void validate(Expression expression) {
        if (expression instanceof Not not) {
            validate(not.expression());
        } else if (expression instanceof Binary binary) {
            validate(binary.left());
            validate(binary.right());
        } else if (expression instanceof Compare compare) {
            Type left = type(compare.left());
            Type right = type(compare.right());
            if (left != right || left == Type.TEXT && !Set.of("==", "!=").contains(compare.operator())) {
                throw new IllegalArgumentException("Incompatible operands for " + compare.operator());
            }
        } else if (expression instanceof Call call) {
            List<Type> signature = call.args().stream().map(RuleEngine::type).toList();
            boolean valid = switch (call.name()) {
                case "COMPLETED" -> signature.equals(List.of(Type.TEXT, Type.TEXT));
                case "ENROLLED" -> signature.equals(List.of(Type.TEXT));
                case "HAS_HOLD" -> signature.isEmpty() || signature.equals(List.of(Type.TEXT));
                case "PREREQS_MET", "COREQS_MET", "CLASHES", "IN_WINDOW" -> signature.isEmpty();
                default -> throw new IllegalArgumentException("Unknown function " + call.name());
            };
            if (!valid) throw new IllegalArgumentException("Invalid arguments for " + call.name());
            if (call.name().equals("COMPLETED") && call.args().get(1) instanceof Literal grade
                    && !Prerequisites.GRADES.containsKey(grade.value())) {
                throw new IllegalArgumentException("Unknown grade " + grade.value());
            }
            if (call.name().equals("COMPLETED") && call.args().get(1) instanceof Attribute grade
                    && !grade.name().equals("policy.repeatGrade")) {
                throw new IllegalArgumentException("MIN_GRADE expects a letter grade or policy.repeatGrade");
            }
        }
    }

    private static Type type(Value value) {
        if (value instanceof Literal literal) return literal.value() instanceof Number ? Type.NUMBER : Type.TEXT;
        if (value instanceof Attribute attribute) {
            Type type = ATTRIBUTES.get(attribute.name());
            if (type == null) throw new IllegalArgumentException("Unknown attribute " + attribute.name());
            return type;
        }
        var addition = (Addition) value;
        if (type(addition.left()) != Type.NUMBER || type(addition.right()) != Type.NUMBER) {
            throw new IllegalArgumentException("Addition requires two numbers");
        }
        return Type.NUMBER;
    }

    private static void validate(Kind kind, Outcome outcome) {
        boolean valid = switch (kind) {
            case HARD -> switch (outcome.effect()) {
                case APPROVE, REJECT, WAITLIST, ESCALATE -> true;
                default -> false;
            };
            case SOFT -> outcome.effect() == Effect.WARN;
            case RANK -> outcome.effect() == Effect.BOOST;
        };
        if (!valid) throw new IllegalArgumentException(kind + " rules cannot use " + outcome.effect());
    }

    private static final class AstBuilder extends RegistrationRulesBaseVisitor<Object> {
        @Override public Object visitRuleDecl(RuleDeclContext node) {
            Kind kind = node.kind() == null ? Kind.HARD : Kind.valueOf(node.kind().getText());
            int priority = node.NUMBER() == null ? 0 : priority(node.NUMBER().getSymbol());
            return new Rule(node.RULE_ID().getText(), kind, priority, (Expression) visit(node.expr()),
                (Outcome) visit(node.action(0)), node.action().size() == 1 ? null : (Outcome) visit(node.action(1)),
                new Location(node.getStart().getLine(), node.getStart().getCharPositionInLine() + 1));
        }
        /** Postcondition: {@code MIN_PRIORITY <= result <= MAX_PRIORITY}; otherwise an {@link AtToken} is thrown. */
        private static int priority(Token token) {
            String text = token.getText();
            int value;
            try {
                value = Integer.parseInt(text);
            } catch (NumberFormatException notWhole) {
                throw new AtToken(token, "PRIORITY must be a whole number from " + MIN_PRIORITY + " to " + MAX_PRIORITY + ", found " + text);
            }
            if (value < MIN_PRIORITY || value > MAX_PRIORITY) {
                throw new AtToken(token, "PRIORITY must be a whole number from " + MIN_PRIORITY + " to " + MAX_PRIORITY + ", found " + text);
            }
            assert value >= MIN_PRIORITY && value <= MAX_PRIORITY;
            return value;
        }
        @Override public Object visitNotExpr(NotExprContext node) { return new Not((Expression) visit(node.expr())); }
        @Override public Object visitParenExpr(ParenExprContext node) { return visit(node.expr()); }
        @Override public Object visitAndExpr(AndExprContext node) { return binary(node.expr(), true); }
        @Override public Object visitOrExpr(OrExprContext node) { return binary(node.expr(), false); }
        private Binary binary(List<ExprContext> nodes, boolean and) {
            return new Binary((Expression) visit(nodes.get(0)), (Expression) visit(nodes.get(1)), and);
        }
        @Override public Object visitCompareExpr(CompareExprContext node) {
            return new Compare((Value) visit(node.operand(0)), (Value) visit(node.operand(1)), node.cmpOp().getText());
        }
        @Override public Object visitFuncExpr(FuncExprContext node) { return visit(node.function()); }
        @Override public Object visitFunction(FunctionContext node) {
            return new Call(node.UPPER().getText(), node.operand().stream().map(operand -> (Value) visit(operand)).toList());
        }
        @Override public Object visitOperand(OperandContext node) {
            Value atom = (Value) visit(node.atom());
            return node.operand() == null ? atom : new Addition((Value) visit(node.operand()), atom);
        }
        @Override public Object visitAtom(AtomContext node) {
            if (node.IDENT().size() == 2) return new Attribute(node.getText());
            if (node.NUMBER() != null) {
                double value = Double.parseDouble(node.getText());
                if (!Double.isFinite(value)) throw new IllegalArgumentException("Number out of range");
                return new Literal(value);
            }
            if (node.STRING() != null) return new Literal(Json.read(node.getText(), String.class));
            return new Literal(node.getText());
        }
        @Override public Object visitAction(ActionContext node) {
            Effect effect = Effect.valueOf(node.getStart().getText());
            Reason reason = null;
            if (node.UPPER() != null) {
                try { reason = Reason.valueOf(node.UPPER().getText()); }
                catch (IllegalArgumentException error) { throw new IllegalArgumentException("Unknown reason " + node.UPPER().getText()); }
            }
            String message = node.STRING() == null ? "" : Json.read(node.STRING().getText(), String.class);
            double boost = node.NUMBER() == null ? 0 : Settings.unit(Double.parseDouble(node.NUMBER().getText()));
            return new Outcome(effect, reason, message, boost);
        }
    }

    private record Interpreter(EvaluationContext context, Prerequisites resolver) {
        boolean test(Expression expression) {
            if (expression instanceof Not not) return !test(not.expression());
            if (expression instanceof Binary binary) {
                return binary.and() ? test(binary.left()) && test(binary.right()) : test(binary.left()) || test(binary.right());
            }
            if (expression instanceof Compare compare) {
                Object left = value(compare.left()), right = value(compare.right());
                int order = left instanceof Number number
                    ? Double.compare(number.doubleValue(), ((Number) right).doubleValue())
                    : ((String) left).compareTo((String) right);
                return switch (compare.operator()) {
                    case "==" -> order == 0; case "!=" -> order != 0; case "<" -> order < 0;
                    case "<=" -> order <= 0; case ">" -> order > 0; case ">=" -> order >= 0;
                    default -> throw new IllegalStateException("Unvalidated comparator");
                };
            }
            Call call = (Call) expression;
            List<Object> args = call.args().stream().map(this::value).toList();
            return switch (call.name()) {
                case "COMPLETED" -> resolver.completed((String) args.get(0), Prerequisites.GRADES.get(args.get(1)));
                case "ENROLLED" -> context.current().contains(args.get(0));
                case "PREREQS_MET" -> context.missing().isEmpty();
                case "COREQS_MET" -> context.course().corequisites().stream().allMatch(code ->
                    context.requested().contains(code) || resolver.completed(code, Prerequisites.GRADES.get("D")));
                case "CLASHES" -> context.schedule().stream().anyMatch(context.offering().slot()::overlaps);
                case "HAS_HOLD" -> args.isEmpty() ? !context.student().holds().isEmpty() : context.student().holds().contains(args.get(0));
                case "IN_WINDOW" -> {
                    Window window = context.term().windows().getOrDefault(context.student().cohort(), context.term().windows().get("*"));
                    yield window != null && window.contains(context.now());
                }
                default -> throw new IllegalStateException("Unvalidated function");
            };
        }

        Object value(Value operand) {
            if (operand instanceof Literal literal) return literal.value();
            if (operand instanceof Attribute attribute) return context.attributes().get(attribute.name());
            Addition addition = (Addition) operand;
            return ((Number) value(addition.left())).doubleValue() + ((Number) value(addition.right())).doubleValue();
        }
    }
}
