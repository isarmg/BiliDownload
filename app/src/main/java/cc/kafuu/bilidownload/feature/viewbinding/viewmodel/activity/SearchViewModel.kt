package cc.kafuu.bilidownload.feature.viewbinding.viewmodel.activity

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import cc.kafuu.bilidownload.common.constant.SearchType
import cc.kafuu.bilidownload.common.core.viewbinding.CoreViewModel
import cc.kafuu.bilidownload.common.ext.liveData
import cc.kafuu.bilidownload.common.room.repository.SearchRecordRepository
import kotlinx.coroutines.launch

class SearchViewModel : CoreViewModel() {
    private val mSearchRequestLiveData = MutableLiveData<String?>(null)
    val searchRequestLiveData = mSearchRequestLiveData.liveData()

    val searchRecordLiveData = SearchRecordRepository.observe()

    fun onSearch(searchText: String, @SearchType searchType: Int) {
        if (searchText.isBlank()) return
        mSearchRequestLiveData.value = searchText
        viewModelScope.launch {
            SearchRecordRepository.add(searchText, searchType)
        }
    }

    fun onSearchRequestHandled(searchText: String) {
        if (mSearchRequestLiveData.value == searchText) {
            mSearchRequestLiveData.value = null
        }
    }
}
