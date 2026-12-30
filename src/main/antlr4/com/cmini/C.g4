grammar C;

// ------------------------------------------------------------------
// Parser rules: a small subset of C
//   int functions, int local variables, arithmetic, comparisons,
//   logical ops, if/else, while, break/continue, return,
//   function calls with int arguments, printf("...", x).
// ------------------------------------------------------------------

program     : funcDef* EOF ;

funcDef     : 'int' ID '(' paramList? ')' compoundStmt ;
paramList   : param (',' param)* ;
param       : 'int' ID ;

compoundStmt: '{' stmt* '}' ;

stmt        : compoundStmt
            | varDecl
            | ifStmt
            | whileStmt
            | returnStmt
            | breakStmt
            | continueStmt
            | exprStmt
            ;

varDecl     : 'int' ID ('=' expression)? ';' ;

ifStmt      : 'if' '(' expression ')' stmt ('else' stmt)? ;
whileStmt   : 'while' '(' expression ')' stmt ;
returnStmt  : 'return' expression? ';' ;
breakStmt   : 'break' ';' ;
continueStmt: 'continue' ';' ;
exprStmt    : expression? ';' ;

expression  : assignExpr ;

assignExpr  : logicOr ( ('=' | '+=' | '-=' | '*=' | '/=') assignExpr )? ;

logicOr     : logicAnd ( '||' logicAnd )* ;
logicAnd    : logicNot ( '&&' logicNot )* ;
logicNot    : '!' logicNot | comparison ;

comparison  : additive ( ('<' | '>' | '<=' | '>=' | '==' | '!=') additive )? ;
additive    : multiplicative ( ('+' | '-') multiplicative )* ;
multiplicative : unary ( ('*' | '/' | '%') unary )* ;
unary       : ('-' | '+') unary | primary ;

primary     : INT_CONST
            | STRING
            | callExpr
            | ID
            | '(' expression ')'
            ;

callExpr    : ID '(' argList? ')' ;
argList     : assignExpr (',' assignExpr)* ;

// ------------------------------------------------------------------
// Lexer rules
// ------------------------------------------------------------------

INT_CONST   : [0-9]+ ;
STRING      : '"' ( '\\' . | ~['"\\] )* '"' ;
ID          : [a-zA-Z_] [a-zA-Z_0-9]* ;

WS          : [ \t\r\n]+ -> skip ;
LINE_COMMENT: '//' ~[\r\n]* -> skip ;
BLOCK_COMMENT: '/*' .*? '*/' -> skip ;