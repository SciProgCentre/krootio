## Usage

---
### Getting geometry as DGeoManager
```
val dGeoManager = buildGeometry("file.root", "FairGeoParSet", "Magnet")
```
---
### Getting geometry as Meta.
```
val kRootFile = KRootFile.open(path) 
val cache = mutableListOf<Meta>() 
val metaGeometry = kRootFile.getObject(key, cache) 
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

### Then close the kRootFile
```
kRootFile.close()
```
