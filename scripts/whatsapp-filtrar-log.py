#!/usr/bin/env python3
"""Filtra o log do whatsapp-sidecar sem expor dados: mostra hora, nível e mensagem do Baileys e as linhas do próprio
sidecar, com qualquer sequência de 8+ dígitos (telefone, LID) trocada por '#'. Não imprime corpo de nó nem texto.

  docker logs -f --since 5m messager-interface-whatsapp-sidecar-1 2>&1 | python3 -u scripts/whatsapp-filtrar-log.py

Use -u (ou PYTHONUNBUFFERED=1) quando a saída for para outro comando (| grep ...); sem isso as linhas ficam retidas.
"""
import json
import re
import sys


def mascarar(valor):
    return re.sub(r"\d{8,}", "#", str(valor))[:160]


def main():
    try:
        for linha in sys.stdin:
            linha = linha.rstrip("\n")
            try:
                j = json.loads(linha)
            except ValueError:
                print("TXT ", mascarar(linha), flush=True)
                continue
            if not isinstance(j, dict):
                print("TXT ", mascarar(linha), flush=True)
                continue
            erro = j.get("err") or j.get("error") or {}
            msg_erro = erro.get("message") if isinstance(erro, dict) else ""
            print(str(j.get("time", ""))[:19], j.get("level"), mascarar(j.get("msg")),
                  mascarar(msg_erro) if msg_erro else "", flush=True)
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
