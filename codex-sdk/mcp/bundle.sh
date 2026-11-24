rm -rf dist-bundle
mkdir -p dist-bundle/node_modules
cp -r dist/*.js dist-bundle
cp -r node_modules/@openai dist-bundle/node_modules/@openai
cp -r node_modules/@modelcontextprotocol dist-bundle/node_modules/@modelcontextprotocol