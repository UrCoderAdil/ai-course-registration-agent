grammar RegistrationRules;

policy : ruleDecl+ EOF ;
ruleDecl : 'RULE'? RULE_ID kind? ('PRIORITY' NUMBER)? ':' 'WHEN' expr 'THEN' action ('OTHERWISE' action)? ';' ;
kind : 'HARD' | 'SOFT' | 'RANK' ;
expr : 'NOT' expr                         # NotExpr
     | expr 'AND' expr                    # AndExpr
     | expr 'OR' expr                     # OrExpr
     | '(' expr ')'                       # ParenExpr
     | operand cmpOp operand              # CompareExpr
     | function                           # FuncExpr
     ;
function : UPPER '(' (operand ('MIN_GRADE' operand)?)? ')' ;
operand : operand '+' atom | atom ;
atom : IDENT '.' IDENT | NUMBER | STRING | UPPER ;
cmpOp : '<' | '<=' | '>' | '>=' | '==' | '!=' ;
action : 'APPROVE' | 'REJECT' UPPER | 'WAITLIST' UPPER | 'ESCALATE' UPPER STRING?
       | 'WARN' UPPER | 'BOOST' NUMBER ;
RULE_ID : 'R' [0-9]+ ;
NUMBER : '-'? [0-9]+ ('.' [0-9]+)? ;
UPPER : [A-Z] [A-Z_0-9]* [+-]? ;
STRING : '"' (~["\\\r\n] | '\\' ["\\nt])* '"' ;
IDENT : [a-zA-Z_] [a-zA-Z_0-9]* ;
WS : [ \r\n\t]+ -> skip ;
COMMENT : '#' ~[\r\n]* -> skip ;
