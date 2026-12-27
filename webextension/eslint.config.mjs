import globals from "globals";

const extensionRules = {
  "no-undef": "error",
  "no-unused-vars": ["error", { argsIgnorePattern: "^_", varsIgnorePattern: "^_", caughtErrorsIgnorePattern: "^_" }],
  "eqeqeq": ["error", "always", { null: "ignore" }],
  "no-var": "error",
  "prefer-const": "error",
  "no-redeclare": "error",
  "no-unreachable": "error",
  "no-constant-condition": ["error", { checkLoops: false }],
  "no-empty": ["error", { allowEmptyCatch: true }],
  "no-shadow-restricted-names": "error",
  "no-dupe-keys": "error",
  "no-duplicate-case": "error"
};

export default [
  {
    files: ["**/mbrowser_ext/background.js", "**/mbrowser_ext/bg/**/*.js"],
    languageOptions: {
      ecmaVersion: 2022,
      sourceType: "script",
      globals: {
        ...globals.browser,
        ...globals.webextensions
      }
    },
    rules: extensionRules
  },
  {
    files: ["**/mbrowser_ext/content.js", "**/mbrowser_ext/content/**/*.js"],
    languageOptions: {
      ecmaVersion: 2022,
      sourceType: "script",
      globals: {
        ...globals.browser,
        ...globals.webextensions,
        // Firefox/GeckoView content-script page-context global (https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/Content_scripts#xhr_and_fetch)
        content: "readonly"
      }
    },
    rules: extensionRules
  },
  {
    files: ["webextension/**/*.mjs"],
    languageOptions: {
      ecmaVersion: 2022,
      sourceType: "module",
      globals: {
        ...globals.node
      }
    },
    rules: extensionRules
  }
];
