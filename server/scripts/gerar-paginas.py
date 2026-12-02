"""Gera server/public/*.html a partir de docs/*.md (Markdown simples: títulos, listas, tabelas, negrito)."""
import html, re, sys, pathlib

RAIZ = pathlib.Path(__file__).resolve().parents[2]
PAGINAS = {'politica-de-privacidade.md': 'privacidade.html', 'o-que-o-app-le.md': 'o-que-o-app-le.html'}
CSS = """body{margin:0;background:#121016;color:#f7f5fa;font:16px/1.6 system-ui,-apple-system,Segoe UI,Roboto,sans-serif}
main{max-width:760px;margin:0 auto;padding:24px 16px 64px}h1{color:#b380ff;font-size:28px;line-height:1.25}
h2{color:#b380ff;font-size:20px;margin-top:32px}a{color:#b380ff}code{background:#261c3b;padding:1px 5px;border-radius:4px}
table{border-collapse:collapse;width:100%;display:block;overflow-x:auto;font-size:14px}
th,td{border:1px solid #2c263a;padding:8px;text-align:left;vertical-align:top}th{background:#1e1a26}"""

def inline(t):
    t = html.escape(t, quote=False)
    t = re.sub(r'\*\*(.+?)\*\*', r'<strong>\1</strong>', t)
    t = re.sub(r'`(.+?)`', r'<code>\1</code>', t)
    return t

def converter(md):
    out, lista, tabela = [], None, []
    def fechar():
        nonlocal lista, tabela
        if lista: out.append(f'</{lista}>'); lista = None
        if tabela:
            linhas = [[c.strip() for c in l.strip('|').split('|')] for l in tabela if not re.match(r'^\|[\s\-|]+\|$', l)]
            out.append('<table><tr>' + ''.join(f'<th>{inline(c)}</th>' for c in linhas[0]) + '</tr>')
            out.extend(['<tr>' + ''.join(f'<td>{inline(c)}</td>' for c in l) + '</tr>' for l in linhas[1:]])
            out.append('</table>'); tabela = []
    for l in md.splitlines():
        if l.startswith('|'): tabela.append(l); continue
        m_ul, m_ol = re.match(r'^- (.*)', l), re.match(r'^\d+\. (.*)', l)
        if m_ul or m_ol:
            tipo = 'ul' if m_ul else 'ol'
            if lista != tipo: fechar(); out.append(f'<{tipo}>'); lista = tipo
            out.append(f'<li>{inline((m_ul or m_ol).group(1))}</li>'); continue
        fechar()
        if l.startswith('# '): out.append(f'<h1>{inline(l[2:])}</h1>')
        elif l.startswith('## '): out.append(f'<h2>{inline(l[3:])}</h2>')
        elif l.startswith('### '): out.append(f'<h3>{inline(l[4:])}</h3>')
        elif l.strip(): out.append(f'<p>{inline(l)}</p>')
    fechar()
    return '\n'.join(out)

for md, nome in PAGINAS.items():
    texto = (RAIZ / 'docs' / md).read_text(encoding='utf-8')
    titulo = texto.splitlines()[0].lstrip('# ').strip()
    pagina = f'<!doctype html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>{html.escape(titulo)}</title><style>{CSS}</style></head><body><main>\n{converter(texto)}\n</main></body></html>\n'
    pagina = pagina.replace('<h2>6. Seus direitos', '<h2 id="excluir-conta">6. Seus direitos')
    (RAIZ / 'server' / 'public' / nome).write_text(pagina, encoding='utf-8')
    print('gerado', nome)
