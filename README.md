## Usage

---

### First, get a Kotlin object storing your root file structure.
```
val kRootFile = KRootFile.open("/path/file.root")
```

---
### Getting a tree
```
val tree = kRootFile.getTree("bmndata;15")
```

---

### Getting a branch
```
 val branch = getBranch(tree, "StsVector")!!
```

---

## Getting an event
```
// for one entry
val event = readBranchData(tree, branch, entry = 6)

// for several entries
val events = readBranchData(tree, branch, entryStart = 6, entryStop = 7)

// for several branches
val events = readBranchesData(tree, listOf(branch1, branch2, branch3), entryStart = 6)
```
### The event stores as DataForge-Meta

---

### Then close the kRootFile
```
kRootFile.close()
```

---

## Tree and Branch

*We don't store trees and branches in Meta by default because in such case we would convert 
```Meta -> BranchView``` every time we are trying to get event and call readBranchData()*

But you can convert them if needed

```
val metaTree = tree.toMeta()
val metaBranch = branch.toMeta()
```

Also, you can get all file structure in Meta:
```
val metaRoot = kRootFile.toMeta()
```

---