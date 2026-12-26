# BitChord（個人用フォーク）

[![Latest release](https://img.shields.io/github/v/release/TeamBitChord/BitChord?style=for-the-badge&labelColor=0d1117)](https://github.com/TeamBitChord/BitChord/releases)
[![License](https://img.shields.io/github/license/TeamBitChord/BitChord?style=for-the-badge&labelColor=0d1117)](https://github.com/TeamBitChord/BitChord/blob/main/LICENSE)
[![Downloads](https://img.shields.io/github/downloads/TeamBitChord/BitChord/total?style=for-the-badge&labelColor=0d1117)](https://github.com/TeamBitChord/BitChord/releases)
[![Listening now](https://api.bitchord.kushagrasingh.in/api/stats/live/badge.svg)](https://api.bitchord.kushagrasingh.in/api/stats/live)

これは [TeamBitChord/BitChord](https://github.com/TeamBitChord/BitChord) の個人用フォークです。本家は Android 向けの YouTube Music クライアントです。

## 本家との違い

歌詞プロバイダを2つ追加しました。

- **LiriQo**：行・文字単位の同期歌詞。優先順位は LRCLIB の直後です
- **プチリリ（PetitLyrics）**：プレーン歌詞。優先順位は Genius の直前で、同期歌詞が当たった場合は問い合わせ自体を行いません（遅延開始）

どちらのプロバイダも、取得した歌詞の曲名・アーティスト名が再生中の曲と一致するかを確認してから表示します。

アプリ内の更新確認は本家ではなく、このフォーク（TobuHituzi/BitChord）のリリースを見に行きます。署名が公式版と異なるため、本家の APK では上書きできません。

それ以外の機能は本家のままです。

## 状態

- 署名済み APK を共有フォルダ、Nextcloud の APK フォルダ、このフォークの GitHub Releases に配置しています
- 署名が公式版と異なるため、公式版が入っている場合は先にアンインストールが必要です
- 本家への追従は毎朝自動で確認しています

## ライセンス

本家のライセンスに従います。リポジトリ内の `LICENSE` を参照してください。
