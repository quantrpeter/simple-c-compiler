grammar C;

// TYPEDEF_ID is never produced by the lexer; the driver rewrites ID tokens
// that denote *uses* of typedef names into this token type (a pre-scan knows
// every typedef name and which positions declare them). This lets the parser
// distinguish type positions from declarator positions without semantic
// knowledge:
//   int a;   ->  a stays ID      -> declarator
//   T x;     ->  T becomes
//               TYPEDEF_ID       -> type specifier
//   typedef int T;  -> the T being declared stays ID -> declarator
// ------------------------------------------------------------------
// A C89 grammar for cmini.
//
// Covers: all declaration specifiers (char/short/int/long, signed/
// unsigned, const/static/extern/register/auto, typedef, struct, union,
// enum), declarators (pointers, arrays, functions), every C89 statement
// (if/else, while, do-while, for, switch/case/default, goto + labels,
// break/continue, return, compound, expression, null), and every C89
// expression (all binary/unary operators, ++/--, cast, sizeof, comma,
// the conditional operator, all assignment operators, function calls,
// array indexing, struct . and ->).
//
// Known grammar-level limitation: a bare multiplication statement such
// as  a * b;  parses as a declaration (C resolves this with typedef
// knowledge; see README).
// ------------------------------------------------------------------

program     : item* EOF ;

// ---- top level: function definition or declaration ----------------
item        : spec+ declarator compoundStmt          // function definition
            | spec+ initDeclList? ';'                // declaration / typedef
            ;

// ---- declarations --------------------------------------------------
initDeclList: initDecl (',' initDecl)* ;
initDecl    : declarator ('=' initializer)? ;        // file scope / members

decl        : spec+ initDeclList? ';' ;              // (used inside blocks)

declarator  : '*' declarator
            | ID postfixDecl* ;
postfixDecl : '(' paramList? ')'                     // function declarator
            | '[' expression? ']'                    // array declarator
            ;

paramList   : paramDecl (',' paramDecl)* ;
paramDecl   : spec+ declarator? ;

initializer : braceInit
            | assignExpr ;
braceInit   : '{' initializer (',' initializer)* '}' ;

// struct / union / enum specifications (bodies optional: references)
spec        : 'void' | 'char' | 'short' | 'int' | 'long'
            | 'signed' | 'unsigned' | 'float' | 'double'
            | 'const' | 'volatile' | 'static' | 'extern' | 'register' | 'auto'
            | 'typedef'
            | structSpec | unionSpec | enumSpec
            | TYPEDEF_ID                             // use of a typedef name
            ;

structSpec  : 'struct' ID ('{' memberList? '}')? ;
unionSpec   : 'union'  ID ('{' memberList? '}')? ;
memberList  : member+ ;
member      : spec+ initDeclList? ';' ;              // members carry no '='

enumSpec    : 'enum' ID? ('{' enumerator (',' enumerator)* '}')? ;   // body optional (reference)
enumerator  : ID ('=' assignExpr)? ;

// abstract type names (sizeof / casts). Stars are a free repetition (so
// sizeof(int **), sizeof(char[5]), sizeof(int *[4]) all parse); abstractRest
// is a single optional tail ('(...)' function or '[...]' array).
typeName    : spec+ ('*')* abstractRest? ;
abstractRest: '(' paramList? ')'
            | '[' expression? ']'
            ;

// ---- statements ----------------------------------------------------
// NOTE: `blockDecl` comes before `exprStmt` so that  T *p;  (typedef
// pointer) parses as a declaration. Statement-level declarators have no
// '(' form, so  foo();  still parses as a call statement.
stmt        : compoundStmt
            | rtlStmt
            | blockDecl
            | ifStmt
            | whileStmt
            | doStmt
            | forStmt
            | switchStmt
            | returnStmt
            | breakStmt
            | continueStmt
            | gotoStmt
            | labelDef
            | exprStmt
            ;

// ---- embedded RTL statement (cmini-HLS) ----------------------------
rtlStmt     : '__rtl' rtlTiming? RTL_BODY
              ':' rtlOperandList?
              ':' rtlOperandList? ';' ;
rtlTiming   : 'combinational'
            | 'latency' '(' INT_CONST ')'
            | 'handshake'
            ;
rtlOperandList : rtlOperand (',' rtlOperand)* ;
rtlOperand  : STRING '(' expression ')' ;

compoundStmt: '{' blockItem* '}' ;
blockItem   : blockDecl | stmt ;

// statement-level declaration: no function declarators (see note above)
blockDecl   : spec+ blockInitDeclList? ';' ;
blockInitDeclList: blockInitDecl (',' blockInitDecl)* ;
blockInitDecl: '*' blockInitDecl
             | ID arraySuffix* ('=' initializer)? ;
arraySuffix : '[' expression? ']' ;

ifStmt      : 'if' '(' expression ')' stmt ('else' stmt)? ;
whileStmt   : 'while' '(' expression ')' stmt ;
doStmt      : 'do' stmt 'while' '(' expression ')' ';' ;
forStmt     : 'for' '(' (blockDecl | expression)? ';' expression? ';' expression? ')' stmt ;
switchStmt  : 'switch' '(' expression ')' '{' caseItem* '}' ;
caseItem    : caseLabel stmt* | defaultLabel stmt* ;
caseLabel   : 'case' assignExpr ':' ;
defaultLabel: 'default' ':' ;

returnStmt  : 'return' expression? ';' ;
breakStmt   : 'break' ';' ;
continueStmt: 'continue' ';' ;
gotoStmt    : 'goto' ID ';' ;
labelDef    : ID ':' stmt ;
exprStmt    : expression? ';' ;

// ---- expressions (C89 precedence, lowest to highest) ---------------
expression  : assignExpr (',' assignExpr)* ;         // comma operator

assignExpr  : conditional (assignOp assignExpr)? ;
assignOp    : '=' | '*=' | '/=' | '%=' | '+=' | '-='
            | '<<=' | '>>=' | '&=' | '^=' | '|=' ;

conditional : logicOrExpr ('?' expression ':' conditional)? ;

logicOrExpr : logicAndExpr ('||' logicAndExpr)* ;
logicAndExpr: bOrExpr ('&&' bOrExpr)* ;
bOrExpr     : bXorExpr ('|' bXorExpr)* ;
bXorExpr    : bAndExpr ('^' bAndExpr)* ;
bAndExpr    : equalityExpr ('&' equalityExpr)* ;
equalityExpr: relationalExpr (('==' | '!=') relationalExpr)* ;
relationalExpr: shiftExpr (('<' | '>' | '<=' | '>=') shiftExpr)* ;
shiftExpr   : additiveExpr (('<<' | '>>') additiveExpr)* ;
additiveExpr: multiplicativeExpr (('+' | '-') multiplicativeExpr)* ;
multiplicativeExpr: unaryExpr (('*' | '/' | '%') unaryExpr)* ;

unaryExpr   : ('+' | '-' | '!' | '~' | '++' | '--' | '*' | '&') castExpr
            | 'sizeof' '(' typeName ')'
            | 'sizeof' castExpr
            | castExpr ;

castExpr    : '(' typeName ')' castExpr
            | postfixExpr ;

postfixExpr : primaryExpr postfixOp* ;
postfixOp   : '[' expression ']'                     // subscript
            | '(' argList? ')'                       // call
            | '.' ID                                 // member
            | '->' ID                                // member via pointer
            | '++' | '--' ;                          // post-increment

argList     : assignExpr (',' assignExpr)* ;

primaryExpr : ID
            | INT_CONST
            | CHAR_CONST
            | STRING
            | '(' expression ')' ;

// ------------------------------------------------------------------
// Lexer
// ------------------------------------------------------------------

INT_CONST   : DecLit | OctLit | HexLit ;
fragment DecLit: [0-9]+ Suffix? ;
fragment OctLit: '0' [0-7]* Suffix? ;
fragment HexLit: '0' [xX] [0-9a-fA-F]+ Suffix? ;
fragment Suffix: [uUlL]* ;

CHAR_CONST  : '\'' ( '\\' . | ~['\\] ) '\'' ;
STRING      : '"' ( '\\' . | ~['"\\] )* '"' ;

ID          : [a-zA-Z_] [a-zA-Z_0-9]* ;

// Raw Verilog body extracted by Main.wrapRtlBlocks before lexing
RTL_BODY    : '@@RTL_BEGIN@@' .*? '@@RTL_END@@' ;

// Never matches real input; exists so the driver can retag ID tokens that
// are uses of typedef names (see note at the top of this file).
TYPEDEF_ID  : '@@TYPEDEF_ID@@' ;

WS          : [ \t\r\n]+ -> skip ;
LINE_COMMENT: '//' ~[\r\n]* -> skip ;
BLOCK_COMMENT: '/*' .*? '*/' -> skip ;