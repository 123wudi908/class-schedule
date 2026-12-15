const {copyFileSync} = require('node:fs')
for (const file of ['index.html','style.css']) copyFileSync('src/'+file, 'dist/'+file)
