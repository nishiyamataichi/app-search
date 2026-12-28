# App Search Widget (Android) 仕様書

## 目的
- ホーム画面に「アプリ検索専用ウィジェット」を1つ配置する。
- Web検索や連絡先検索のノイズを完全に排除し、端末内アプリを爆速で起動できる個人用ツールを作る。

## 技術スタック・制約
- 言語: Kotlin
- UI: Jetpack Compose (検索画面) / XML RemoteViews (ホーム画面ウィジェット)
- Min SDK: 26 (Android 8.0)
- Target SDK: 35
- ネットワーク権限 (`INTERNET`) は一切付与しない（完全オフライン）。

## 必須機能
1. **ホーム画面ウィジェット (`SearchWidgetProvider`)**
   - 角丸のモダンな検索バー風デザイン（虫眼鏡アイコン＋「アプリを検索...」）。
   - タップすると `SearchActivity` を起動する。
2. **検索オーバーレイ画面 (`SearchActivity`)**
   - 背景は半透明＋ディム（ホーム画面の壁紙がうっすら透ける）。
   - 起動直後に検索入力欄へ自動でフォーカスを当て、ソフトキーボードを即座に表示する。
   - 入力文字に応じて端末内アプリをリアルタイムでフィルタリングして一覧表示（アイコン＋アプリ名）。
   - 候補タップで該当アプリを起動し、`SearchActivity` は `finish()` で閉じる。
   - 背景タップまたは戻るボタンで閉じる。
3. **アプリ取得・検索ロジック (`AppRepository`)**
   - `AndroidManifest.xml` の `<queries>` で `CATEGORY_LAUNCHER` のみ取得。
   - 大文字・小文字を区別しない部分一致。
   - 日本語検索のゆらぎ吸収（ひらがな・カタカナを正規化して比較）。

## ファイル構成（最小構成）
- `app/src/main/AndroidManifest.xml`
- `app/src/main/java/com/example/appsearch/SearchActivity.kt`
- `app/src/main/java/com/example/appsearch/AppRepository.kt`
- `app/src/main/java/com/example/appsearch/SearchWidgetProvider.kt`
- `app/src/main/res/layout/widget_search.xml`
- `app/src/main/res/drawable/bg_widget_search.xml`
- `app/src/main/res/values/themes.xml`
- `app/src/main/res/xml/search_widget_info.xml`
