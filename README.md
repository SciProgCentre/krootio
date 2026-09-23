## Usage

---

### First, get a Kotlin object storing your root file structure.
```
val kRootFile = KRootFile.open("/path/file.root")
```

---
### Getting geometry
```
val obj = kRootFile.getObject("FairGeoParSet")
```
returns DataForge-Meta

---
### Getting a Tree
```
// one tree
val tree = kRootFile.getTree("bmndata;15")

// several trees
val trees = kRootFile.getTreesList(listOf("tree1", "tree2"))
```

---

### Getting a Branch
```
// one branch
val branch = kRootFile.getBranch(tree, "StsVector")
 
// several branches
val branches = kRootFile.getBranchesList(listOf("StsVector", "StsHit"))
```

---

## Getting an Event
```
// one entry
val event = readBranchData(tree, branch, entry = 6)

// several entries
val events = readBranchData(tree, branch, entryStart = 6, entryStop = 7)

// several branches
val events = readBranchesData(tree, listOf(branch1, branch2), entryStart = 1, entryStop = 100)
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